package cn.eado1027.track;

import java.util.Locale;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Defensive parser for the vehicle lines exposed by the head-unit log.
 *
 * Different FYT builds use slightly different labels.  The parser therefore
 * accepts verified vehicle fields such as Current_PowerStatus, the stock
 * Current_Gear report, and HVAC property IDs.
 * It never retains the raw log line.
 */
public final class CarState {
    public enum Power { UNKNOWN, OFF, ACC, ON }

    private static final Pattern STOCK_POWER = Pattern.compile(
            "\\bCurrent_PowerStatus\\s*[:=]\\s*\\[?([A-Za-z0-9_+-]+)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern IGNITION_STATE = Pattern.compile(
            "\\bignitionState\\s*[:=]\\s*\\[?([A-Za-z0-9_+-]+)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern POWER_MUX = Pattern.compile(
            "mux_save_can_power_status\\s*,\\s*status\\s*[:=]\\s*[(\\[]?(\\d+)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern STOCK_GEAR = Pattern.compile(
            "(?<![A-Za-z0-9_.#-])DefHal#2\\.4\\.0801(?:\\s*\\(\\s*\\d+\\s*\\))?"
                    + "\\s*:\\s*R:\\s*Current_Gear\\s*:\\s*([PRND]|UNAVAILABLE)\\s*$");
    private static final Pattern EXPLICIT_GEAR = Pattern.compile(
            "\\s*(?:gear|挡位)\\s*[:=]\\s*([PRND])\\s*", Pattern.CASE_INSENSITIVE);
    // Only the property store supplies both endpoints of the first switch action.
    private static final Pattern AC_POWER_CHANGE = Pattern.compile(
            "^(?:[VDIWEF]/)?VehPropStore#2\\.4\\.0801\\s*\\(\\s*\\d+\\s*\\)\\s*:\\s*R:\\s*"
            + "prop:\\s*0x(15400505|1540050a|15400510)\\s*,\\s*Value new:\\s*0x0*([123])\\(\\2\\)"
            + "\\s*,\\s*old:\\s*0x0*([123])\\(\\3\\)\\s*,\\s*are[ad]Id:\\s*0x0*f\\(15\\)\\s*$",
            Pattern.CASE_INSENSITIVE);
    // A second source for the lever release and fan position if a CarValue callback was missed.
    private static final Pattern STORE_SAMPLE = Pattern.compile(
            "^I/VehPropStore#2\\.4\\.0801\\s*\\(\\s*\\d+\\s*\\)\\s*:\\s*R:\\s*"
            + "prop:\\s*0x(21400a36|21400a38|15400514)\\s*,\\s*Value new:\\s*0x([0-9a-f]{1,8})\\((\\d{1,2})\\)\\s*,"
            + "\\s*old:\\s*0x([0-9a-f]{1,8})\\((\\d{1,2})\\)\\s*,\\s*are[ad]Id:\\s*0x(0+|0*f)\\((0|15)\\)\\s*$",
            Pattern.CASE_INSENSITIVE);
    // Display only confirmed vehicle samples. Generic "temp" logs may describe the cabin or MCU.
    private static final Pattern CLIMATE_SAMPLE = Pattern.compile(
            "\\bCarValue\\{\\s*PropId\\s*=\\s*(0x[0-9a-f]+|\\d+)\\s*,\\s*AreaId\\s*=\\s*(0x[0-9a-f]+|\\d+)"
            + "\\s*,\\s*Value\\s*=\\s*(-?\\d+(?:\\.\\d+)?)\\s*,\\s*Status\\s*=\\s*(\\d+)"
            + "(?:\\s*,\\s*Timestamp\\s*=\\s*(\\d+))?\\s*\\}", Pattern.CASE_INSENSITIVE);
    private static final Pattern PROP = Pattern.compile(
            "PropId\\s*=\\s*(0x[0-9a-fA-F]+|\\d+)[^}]*Value\\s*=\\s*([-+]?\\d+(?:\\.\\d+)?)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern KEY_VALUE = Pattern.compile(
            "(headlight|head_light|大灯|近光|远光)\\s*[:=]\\s*([A-Za-z0-9_+-]+)",
            Pattern.CASE_INSENSITIVE);
    static final String HAZARD_CHANGE_PREFIX = "[Pp]rop:\\s*0[xX]2940341[bB]\\s*,";
    private static final Pattern HAZARD_CHANGE = Pattern.compile(HAZARD_CHANGE_PREFIX
            + "\\s*Value new:\\s*0x[0-9a-f]+\\(([01])\\)\\s*,\\s*old:\\s*0x[0-9a-f]+\\((\\d+)\\)"
            + "\\s*,\\s*are[ad]Id:\\s*0x0\\(0\\)", Pattern.CASE_INSENSITIVE);

    // Stable Android-car property IDs used by the original vehicle parser.
    private static final long HVAC_FAN = 0x15400514L;
    private static final long HVAC_TEMP = 0x15600503L;
    private static final long HVAC_FAN_DIR = 0x15400501L;
    private static final long HVAC_AC = 0x15400505L;
    private static final long HVAC_POWER = 0x15400510L;
    private static final long HVAC_AUTO = 0x1540050AL;
    private static final long TURN_LEFT = 0x21400A36L;
    private static final long TURN_RIGHT = 0x21400A38L;
    private static final long HEADLIGHT_SWITCH = 0x11400E10L;

    private Power power = Power.UNKNOWN;
    private Power lastConfirmedPower = Power.UNKNOWN;
    private boolean stockPowerSeen;
    private String gear;
    private String lastConfirmedGear;
    private Boolean headlightOn;
    private boolean headlightSwitchKnown;
    private Boolean turnLeftOn;
    private Boolean turnRightOn;
    private long leftEdgeAt = -1, rightEdgeAt = -1, hazardEdgeAt = -1;
    private static final long CALLBACK_PAIR_MS = 500L;
    private Boolean hazardOn;
    private final long[] climateTime = new long[6];
    private Boolean lastAcSwitchEvent;
    private long lastAcOnAt = -1;
    private Integer lastFanEvent;
    private Boolean acAuto, compressor;
    private boolean systemOff;
    private long fanRevision;
    private static final Pattern PANEL_FAN = Pattern.compile(
            "^I/SystemUI[(] *[1-9][0-9]*[)]: +(?:mHvacWindLevel *= *> *|HvacController> +(?:onAirWindLevelChange mHvacWindLevel|hvacEventCallback ID_HVAC_FAN_SPEED_ACK windLevel) *= *)([0-9]{1,2}) *$");
    private String acMode;
    private long updatedAt;
    // Panel redraws are display snapshots, not temperature adjustment events.
    private static final Pattern DRIVER_TEMP = Pattern.compile(
            "^I/SystemUI[(] *[1-9][0-9]*[)]: +mDriverTemp *= *> *(-?[0-9]{1,3}(?:[.][0-9]+)?) *$");
    private Float panelDegrees;
    private Climate climate = Climate.EMPTY;
    private volatile Climate visibleClimate = Climate.EMPTY;

    static final class Climate {
        static final Climate EMPTY = new Climate(null, null, null, false, null);
        final Boolean compressor;
        boolean blowing() {
            return !automatic && Boolean.TRUE.equals(enabled) && fan != null && fan > 0
                    && !Boolean.TRUE.equals(compressor);
        }
        final boolean automatic;
        final Boolean enabled;
        final Float setPoint;
        final Integer fan;
        final String temperatureText, fanText, description;

        private Climate(Boolean enabled, Float setPoint, Integer fan, boolean automatic, Boolean compressor) {
            this.compressor = compressor;
            this.automatic = automatic;
            this.enabled = enabled;
            this.setPoint = setPoint;
            this.fan = fan;
            temperatureText = setPoint == null ? "--°C" : Snapshot.format(setPoint) + "°C";
            fanText = fan == null ? "--档" : fan + "档";
            description = Boolean.FALSE.equals(enabled) ? "空调关闭"
                    : (enabled == null ? "空调开关未知" : blowing() ? "送风" : "空调开启") + "，设定温度"
                    + (setPoint == null ? "未知" : temperatureText) + "，风量" + (fan == null ? "未知" : fanText);
        }

        Climate with(Boolean on, Float degrees, Integer level) {
            if (same(enabled, on) && same(setPoint, degrees) && same(fan, level)) return this;
            return new Climate(on, degrees, level, automatic, compressor);
        }
        Climate withModes(boolean auto, Boolean ac) {
            return automatic == auto && same(compressor, ac) ? this : new Climate(enabled, setPoint, fan, auto, ac);
        }
    }

    private final VehicleClosureState closures = new VehicleClosureState();

    public static final class Snapshot {
        public final Power power;
        /** Compatibility for binary consumers. ACC and UNKNOWN carry no ON/OFF assertion. */
        public final Boolean engineOn;
        public final String gear;
        public final Boolean headlightOn;
        public final Boolean turnLeftOn;
        public final Boolean turnRightOn;
        public final Boolean hazardOn;
        public final Boolean acOn;
        public final Boolean acAuto;
        public final String acMode;
        public final Float acTemperature;
        public final Integer acFan;
        final Climate climate;
        public final long updatedAt;

        Snapshot(Power power, String gear, Boolean headlightOn,
                Boolean turnLeftOn, Boolean turnRightOn, Boolean hazardOn,
                Boolean acOn, Boolean acAuto, String acMode, Float acTemperature,
                Integer acFan, long updatedAt, Climate climate) {
            this.power = power;
            this.engineOn = power == Power.ON ? Boolean.TRUE : power == Power.OFF ? Boolean.FALSE : null;
            this.gear = gear;
            this.headlightOn = headlightOn;
            this.turnLeftOn = turnLeftOn;
            this.turnRightOn = turnRightOn;
            this.hazardOn = hazardOn;
            this.acOn = acOn;
            this.acAuto = acAuto;
            this.acMode = acMode;
            this.acTemperature = acTemperature;
            this.acFan = acFan;
            this.climate = climate;
            this.updatedAt = updatedAt;
        }

        public String summary() {
            StringBuilder value = new StringBuilder();
            if (power == Power.ACC) value.append("附件供电 (ACC)");
            else if (power == Power.ON) value.append("上电");
            else if (power == Power.OFF) value.append("断电");
            if (gear != null) append(value, gear + "挡");
            if (headlightOn != null) append(value, headlightOn ? "大灯开" : "大灯关");
            if (acOn != null) append(value, acOn ? "空调开" : "空调关");
            if (acTemperature != null) append(value, format(acTemperature) + "℃");
            if (acFan != null) append(value, "风量" + acFan);
            return value.length() == 0 ? "车辆状态待获取" : value.toString();
        }

        private static void append(StringBuilder value, String text) {
            if (value.length() > 0) value.append(" · ");
            value.append(text);
        }
        private static String format(float value) {
            return value == Math.round(value) ? Integer.toString(Math.round(value)) : String.format(Locale.CHINA, "%.1f", value);
        }
    }

    public static final class Update {
        public final Snapshot before;
        public final Snapshot after;
        /** All user-visible events caused by one source line, in priority order. */
        public final List<Events.Event> events;
        /** Compatibility accessor for callers that only need the first event. */
        public final Events.Event event;
        // A cached snapshot alone cannot distinguish an old value from a fresh report.
        final boolean stockGearReport, hazardReport, powerReport;

        Update(Snapshot before, Snapshot after, Events.Event event) {
            this(before, after, event == null ? Collections.<Events.Event>emptyList()
                    : Collections.singletonList(event));
        }

        Update(Snapshot before, Snapshot after, List<Events.Event> events) {
            this(before, after, events, false, false, false);
        }

        private Update(Snapshot before, Snapshot after, List<Events.Event> events,
                boolean stockGearReport, boolean hazardReport, boolean powerReport) {
            this.stockGearReport = stockGearReport;
            this.hazardReport = hazardReport;
            this.powerReport = powerReport;
            this.before = before;
            this.after = after;
            List<Events.Event> safe = events == null ? Collections.<Events.Event>emptyList()
                    : new ArrayList<Events.Event>(events);
            this.events = Collections.unmodifiableList(safe);
            this.event = safe.isEmpty() ? null : safe.get(0);
        }
    }

    public synchronized Snapshot snapshot() { return makeSnapshot(); }

    Climate climateReading() { return visibleClimate; }

    private void publishClimate() {
        visibleClimate = panelDegrees == null ? climate
                : climate.with(climate.enabled, panelDegrees, climate.fan);
    }

    synchronized void observePanel(String line) {
        if (power == Power.OFF) return;
        Matcher wind = PANEL_FAN.matcher(line);
        if (wind.matches()) {
            int level = intValue(wind.group(1), -1);
            boolean acknowledged = line.contains("ID_HVAC_FAN_SPEED_ACK");
            if (level >= 0 && level <= 12 && (!systemOff || level == 0 || acknowledged)) {
                // A panel redraw is a silent baseline, not a fan adjustment.
                applyFan(level);
                publishClimate();
            }
            return;
        }
        Matcher m = DRIVER_TEMP.matcher(line);
        if (!m.matches()) return;
        Float next = setPoint(floatValue(m.group(1), Float.NaN), true);
        temperatureRevision++;
        if (same(next, panelDegrees)) return;
        panelDegrees = next;
        publishClimate();
    }

    synchronized void setDoorDetection(boolean enabled) {
        closures.setDoorDetection(enabled);
    }

    synchronized boolean closureOpen(String key) { return closures.isOpen(key); }
    synchronized String doorReminder() {
        return power == Power.OFF ? null : closures.reminder();
    }

    synchronized void resetSession() {
        closures.reset();
        turnLeftOn = turnRightOn = null;
        leftEdgeAt = rightEdgeAt = hazardEdgeAt = -1;
        power = lastConfirmedPower = Power.UNKNOWN;
        stockPowerSeen = false;
        gear = lastConfirmedGear = null;
        hazardOn = null;
        resetClimate();
    }

    public synchronized Update apply(String original) {
        return apply(original, true);
    }

    synchronized Update apply(String original, boolean allowLogHeadlight) {
        return apply(original, allowLogHeadlight, -1L);
    }

    synchronized Update apply(String original, boolean allowLogHeadlight, long stamp) {
        if (original == null || original.isEmpty()) return null;
        String closureEvent = closures.apply(original);
        if (closureEvent == null && !relevant(original)) return null;
        Snapshot before = makeSnapshot();
        String previousConfirmedGear = lastConfirmedGear;
        String line = original.replace('：', ':');
        boolean powerReport = parsePower(line);
        if (powerReport && power == Power.OFF) {
            resetClimate();
            closures.resetDoors();
        }
        boolean stockGearReport = parseGear(line);
        Climate beforeClimate = climate;
        long storeChange = parseStoreSample(line);
        boolean acSwitched = parseAc(line, stamp, before.acOn, storeChange);
        boolean hazardReport = parseHazard(line);
        parseLights(line, allowLogHeadlight);
        if (climate != beforeClimate || before.acAuto != acAuto || !same(climate.compressor, compressor)) {
            climate = climate.withModes(Boolean.TRUE.equals(acAuto), compressor);
            publishClimate();
        }
        if (closureEvent != null || !sameSnapshot(before, makeSnapshot())) {
            updatedAt = System.currentTimeMillis();
        }
        Snapshot after = makeSnapshot();
        ArrayList<Events.Event> events = new ArrayList<Events.Event>();
        if (closureEvent != null) addEvent(events, Events.get(closureEvent));
        // ACC and temporary loss of data invalidate the live binary signal,
        // but only a change between confirmed endpoints merits a voice prompt.
        if (powerReport && (power == Power.ON || power == Power.OFF)) {
            if (lastConfirmedPower != Power.UNKNOWN && lastConfirmedPower != power)
                addEvent(events, Events.get(power == Power.ON ? "engine_start" : "engine_stop"));
            lastConfirmedPower = power;
        }
        if (acSwitched) addEvent(events, Events.get(after.acOn ? "ac_on" : "ac_off"));
        events.addAll(eventsFor(before, after, previousConfirmedGear, storeChange));
        // A native 1 -> 2 (or switch 0 -> 1) edge proves a new operation even
        // when the preceding release was lost. A repeated level never does.
        if (stamp >= 0) {
            if (Boolean.TRUE.equals(after.turnLeftOn)) {
                if (!Boolean.TRUE.equals(before.turnLeftOn)) leftEdgeAt = stamp;
                else if (storeChange == TURN_LEFT && stamp - leftEdgeAt > CALLBACK_PAIR_MS) {
                    leftEdgeAt = stamp;
                    addEvent(events, Events.get("turn_left_on"));
                }
            }
            if (Boolean.TRUE.equals(after.turnRightOn)) {
                if (!Boolean.TRUE.equals(before.turnRightOn)) rightEdgeAt = stamp;
                else if (storeChange == TURN_RIGHT && stamp - rightEdgeAt > CALLBACK_PAIR_MS) {
                    rightEdgeAt = stamp;
                    addEvent(events, Events.get("turn_right_on"));
                }
            }
            if (hazardReport && Boolean.TRUE.equals(after.hazardOn)) {
                if (!Boolean.TRUE.equals(before.hazardOn)) hazardEdgeAt = stamp;
                else if (stamp - hazardEdgeAt > CALLBACK_PAIR_MS && isFreshHazardEdge(line)) {
                    hazardEdgeAt = stamp;
                    addEvent(events, Events.get("hazard_on"));
                }
            }
        }
        return new Update(before, after, events, stockGearReport, hazardReport, powerReport);
    }

    synchronized Update setHeadlightFromVehicle(boolean enabled, boolean notify) {
        if (headlightSwitchKnown) return null;
        Snapshot before = makeSnapshot();
        headlightOn = enabled;
        if (!same(before.headlightOn, headlightOn)) updatedAt = System.currentTimeMillis();
        Snapshot after = makeSnapshot();
        List<Events.Event> events = notify
                ? eventsFor(before, after, lastConfirmedGear, 0) : Collections.<Events.Event>emptyList();
        return new Update(before, after, events);
    }

    private boolean relevant(String line) {
        String lower = line.toLowerCase(Locale.US);
        return lower.contains("power") || lower.contains("ignition") || lower.contains("gear")
                || lower.contains("挡") || lower.contains("hvac") || lower.contains("aircondition")
                || lower.contains("climate") || lower.contains("空调") || lower.contains("temp")
                || lower.contains("wind") || lower.contains("fan") || lower.contains("大灯")
                || lower.contains("headlight") || lower.contains("head_light") || lower.contains("近光")
                || lower.contains("远光") || lower.contains("turn_") || lower.contains("hazard")
                || lower.contains("双闪") || lower.contains("propi") || lower.contains("propid")
                || lower.contains("0x2940341b") || lower.contains("0x15400505") || lower.contains("0x1540050a") || lower.contains("0x15400510")
                || lower.contains("0x21400a3") || lower.contains("0x15400514");
    }

    private boolean parsePower(String line) {
        Matcher stock = STOCK_POWER.matcher(line);
        if (stock.find()) {
            // Do not compare a binary fallback with the first native reading.
            if (!stockPowerSeen) lastConfirmedPower = Power.UNKNOWN;
            stockPowerSeen = true;
            power = parsePowerToken(stock.group(1));
            return true;
        }
        if (stockPowerSeen) return false;
        Matcher ignition = IGNITION_STATE.matcher(line);
        if (ignition.find()) {
            power = parsePowerToken(ignition.group(1));
            return true;
        }
        Matcher mux = POWER_MUX.matcher(line);
        if (!mux.find()) return false;
        String token = mux.group(1);
        if (token.equals("0")) power = Power.OFF;
        else if (token.equals("1")) power = Power.ON;
        else return false;
        return true;
    }

    private static Power parsePowerToken(String value) {
        String token = value.toUpperCase(Locale.US);
        if (token.equals("ACC")) return Power.ACC;
        if (token.matches("OFF|STOP|STOPPED|FALSE|0|POWER_OFF|IGNITION_OFF")) return Power.OFF;
        if (token.matches("ON|START|RUN|RUNNING|TRUE|1|POWER_ON|IGNITION_ON")) return Power.ON;
        return Power.UNKNOWN;
    }

    private boolean parseGear(String line) {
        // Android and OTA logs report different numeric enums for the same
        // physical shift. Only the stock tag is authoritative in vehicle logs.
        Matcher stock = STOCK_GEAR.matcher(line);
        if (stock.find()) {
            String value = stock.group(1);
            if (value.equals("UNAVAILABLE")) gear = null;
            else gear = lastConfirmedGear = value;
            return true;
        }
        Matcher explicit = EXPLICIT_GEAR.matcher(line);
        if (explicit.matches()) gear = lastConfirmedGear = explicit.group(1).toUpperCase(Locale.US);
        return false;
    }

    // The driver's set point is reported on change only. Never replay vehicle
    // events to restore it. An invalid new sample supersedes an older good one.
    static final class SetPointHistory {
        static final long WINDOW_MS = 2 * 60 * 60 * 1000L;
        private long timestamp;
        private Float degrees;

        private boolean panel;
        private Integer fan;

        void observePanelFan(String line, long ageMs) {
            if (ageMs < 0 || ageMs > 30000) return;
            Matcher m = PANEL_FAN.matcher(line);
            if (!m.matches()) return;
            int value = intValue(m.group(1), -1);
            fan = value >= 0 && value <= 12 ? value : null;
        }

        void observe(String line, long nowNs) {
            Matcher display = DRIVER_TEMP.matcher(line);
            if (display.matches()) {
                degrees = setPoint(floatValue(display.group(1), Float.NaN), true);
                panel = true;
                return;
            }
            Matcher m = CLIMATE_SAMPLE.matcher(line);
            while (m.find()) {
                if (number(m.group(1)) != HVAC_TEMP || number(m.group(2)) != 1 || m.group(5) == null) continue;
                long ns = number(m.group(5));
                if (ns <= timestamp || ns > nowNs || nowNs - ns > WINDOW_MS * 1000000L) continue;
                timestamp = ns;
                panel = false;
                degrees = setPoint(floatValue(m.group(3), Float.NaN), "0".equals(m.group(4)));
            }
        }
    }

    private static Float setPoint(float v, boolean valid) {
        return valid && v >= 5 && v <= 45 ? Float.valueOf(v) : null;
    }

    synchronized long fanRevision() { return fanRevision; }

    synchronized boolean restoreFan(SetPointHistory history, long revision) {
        if (power == Power.OFF || systemOff || fanRevision != revision || climate.fan != null
                || history.fan == null) return false;
        applyFan(history.fan);
        publishClimate();
        return true;
    }

    private long temperatureRevision;
    synchronized long temperatureRevision() { return temperatureRevision; }

    synchronized boolean restoreSetPoint(SetPointHistory history, long revision) {
        if (temperatureRevision != revision || power == Power.OFF || climate.setPoint != null
                || climateTime[3] != 0 || history.degrees == null) return false;
        climateTime[3] = history.timestamp;
        if (history.panel) panelDegrees = history.degrees;
        else climate = climate.with(climate.enabled, history.degrees, climate.fan);
        publishClimate();
        return true;
    }

    private void resetClimate() {
        temperatureRevision++;
        fanRevision++;
        compressor = null;
        systemOff = false;
        lastAcSwitchEvent = null;
        lastAcOnAt = -1;
        lastFanEvent = null;
        acAuto = null;
        acMode = null;
        panelDegrees = null;
        visibleClimate = climate = Climate.EMPTY;
        java.util.Arrays.fill(climateTime, 0L);
    }

    private boolean parseAc(String line, long stamp, Boolean before, long storeChange) {
        Boolean wasCompressor = compressor;
        Boolean wasAuto = acAuto;
        // A native 0 -> nonzero fan edge is a deliberate start even when
        // the compressor stays off and no initial level reached the reader.
        boolean edge = before == null && storeChange == HVAC_FAN && positiveFan()
                && oldFanWasZero(line);
        boolean autoEdge = false;
        if (line.contains("154005") && line.contains("VehPropStore#")) {
            Matcher change = AC_POWER_CHANGE.matcher(line);
            if (change.matches()) {
                long id = number("0x" + change.group(1));
                int next = intValue(change.group(2), -1);
                int old = intValue(change.group(3), -1);
                if (id == HVAC_POWER || (old <= 2 && next <= 2)) {
                    applySwitch(id, next);
                    autoEdge = id == HVAC_AUTO && old == 1 && next == 2;
                    edge = autoEdge || (old != next && ((id == HVAC_AC && next == 2
                            && !Boolean.TRUE.equals(acAuto) && !positiveFan())
                            || (id == HVAC_POWER && next == 3)));
                }
            }
        }
        if (line.contains("CarValue{") || line.toLowerCase(Locale.US).contains("carvalue{")) {
            Matcher m = CLIMATE_SAMPLE.matcher(line);
            while (m.find()) {
                long id = number(m.group(1)), area = number(m.group(2));
                if (area != 15 && !(id == HVAC_TEMP && area == 1)) continue;
                int slot = id == HVAC_AC ? 0 : id == HVAC_AUTO ? 1 : id == HVAC_POWER ? 2
                        : id == HVAC_TEMP ? 3 : id == HVAC_FAN ? 4 : id == HVAC_FAN_DIR ? 5 : -1;
                if (slot < 0) continue;
                long timestamp = m.group(5) == null ? 0 : number(m.group(5));
                if (timestamp > 0) {
                    if (timestamp <= climateTime[slot]) continue;
                    climateTime[slot] = timestamp;
                }
                float v = floatValue(m.group(3), Float.NaN);
                boolean valid = "0".equals(m.group(4));
                if (id == HVAC_TEMP) {
                    temperatureRevision++;
                    if (panelDegrees != null) {
                        panelDegrees = null;
                        publishClimate();
                    }
                    Float degrees = setPoint(v, valid);
                    climate = climate.with(climate.enabled, degrees, climate.fan);
                } else if (id == HVAC_FAN) {
                    Integer level = valid && v >= 0 && v <= 12 && v == Math.round(v) ? Integer.valueOf((int)v) : null;
                    applyFan(level);
                } else if (id == HVAC_FAN_DIR) {
                    acMode = valid ? fanDirection(Math.round(v)) : null;
                } else if (valid && (v == 1 || v == 2 || (id == HVAC_POWER && v == 3))) {
                    applySwitch(id, (int)v);
                } else if (id == HVAC_AC) {
                    compressor = null;
                    if (!systemOff && !Boolean.TRUE.equals(acAuto) && !positiveFan())
                        climate = climate.with(null, climate.setPoint, climate.fan);
                } else if (id == HVAC_AUTO) {
                    acAuto = null;
                }
            }
        }

        // The first level is a baseline. A native old/new edge also identifies
        // the first real action when no baseline reached the launcher.
        Boolean after = climate.enabled;
        boolean autoStarted = Boolean.TRUE.equals(acAuto) && (Boolean.FALSE.equals(wasAuto)
                || (wasAuto == null && Boolean.FALSE.equals(wasCompressor)));
        if (after == null) {
            lastAcSwitchEvent = null;
            return false;
        }
        if (storeChange == -HVAC_FAN) return false;
        boolean acStarted = Boolean.FALSE.equals(wasCompressor) && Boolean.TRUE.equals(compressor)
                && !Boolean.TRUE.equals(acAuto) && !positiveFan();
        if (!edge && !autoStarted && !acStarted && (before == null || before.equals(after))) return false;
        // A deliberate switch from manual to AUTO can leave the unit on.
        // Pair its compressor echo without treating every AUTO level as a tap.
        boolean enteredAuto = autoStarted || (autoEdge && !Boolean.TRUE.equals(wasAuto));
        boolean paired = stamp >= 0 && lastAcOnAt >= 0 && stamp - lastAcOnAt <= CALLBACK_PAIR_MS;
        if (after.equals(lastAcSwitchEvent) && (!enteredAuto || paired)) return false;
        lastAcSwitchEvent = after;
        lastAcOnAt = after ? stamp : -1;
        return true;
    }

    private static boolean oldFanWasZero(String line) {
        Matcher sample = STORE_SAMPLE.matcher(line);
        return sample.matches() && intValue(sample.group(5), -1) == 0;
    }

    private boolean positiveFan() {
        return climate.fan != null && climate.fan > 0;
    }

    private void applyFan(Integer level) {
        fanRevision++;
        Boolean on = climate.enabled;
        if (level != null && level > 0) {
            systemOff = false;
            on = true;
        } else if (!systemOff && !Boolean.TRUE.equals(acAuto) && !Boolean.TRUE.equals(compressor)) {
            on = level == null ? null : Boolean.FALSE;
        }
        if (!same(on, climate.enabled)) lastAcSwitchEvent = null;
        if (Boolean.FALSE.equals(on)) lastFanEvent = null;
        climate = climate.with(on, climate.setPoint, level);
    }

    private void applySwitch(long id, int value) {
        if (id == HVAC_POWER) {
            // Only 3 is a confirmed system shutdown on this head unit.
            if (value != 3) {
                // Release the shutdown latch, but wait for actual blower or AUTO feedback.
                systemOff = false;
                return;
            }
            fanRevision++;
            systemOff = true;
            compressor = null;
            acAuto = false;
            lastFanEvent = null;
            climate = climate.with(false, climate.setPoint, null);
            return;
        }
        if (id == HVAC_AUTO) {
            acAuto = value == 2;
            if (!acAuto) return;
        } else {
            // A/C is compressor demand. It can be off while the blower runs.
            compressor = value == 2;
            if (!compressor) {
                if (systemOff || Boolean.TRUE.equals(acAuto) || positiveFan()) return;
                // With no blower sample there is no evidence of a full shutdown.
                climate = climate.with(climate.fan == null ? null : Boolean.FALSE, climate.setPoint, climate.fan);
                return;
            }
        }
        systemOff = false;
        climate = climate.with(true, climate.setPoint, climate.fan);
    }

    private long parseStoreSample(String line) {
        if (!line.startsWith("I/VehPropStore#")) return 0;
        Matcher m = STORE_SAMPLE.matcher(line);
        if (!m.matches()) return 0;
        long prop = number("0x" + m.group(1));
        int value = intValue(m.group(3), -1), old = intValue(m.group(5), -1);
        int area = intValue(m.group(7), -1);
        if (number("0x" + m.group(2)) != value || number("0x" + m.group(4)) != old
                || number("0x" + m.group(6)) != area) return 0;
        if (prop == HVAC_FAN) {
            // Only a change supplies an adjustment. A heartbeat must not announce startup.
            if (area == 15 && value >= 0 && value <= 12 && old >= 0 && old <= 12) {
                if (systemOff && value == old && value > 0) return 0;
                applyFan(value);
                return value == old ? -HVAC_FAN : HVAC_FAN;
            }
            return 0;
        }
        if (area != 0 || (value != 1 && value != 2) || (old != 1 && old != 2)) return 0;
        if (value == 1) {
            if (prop == TURN_LEFT) turnLeftOn = false;
            if (prop == TURN_RIGHT) turnRightOn = false;
        } else if (old == 1) {
            if (prop == TURN_LEFT) turnLeftOn = true;
            if (prop == TURN_RIGHT) turnRightOn = true;
            return prop;
        }
        return 0;
    }

    private static boolean isFreshHazardEdge(String line) {
        Matcher m = HAZARD_CHANGE.matcher(line);
        return m.find() && "1".equals(m.group(1)) && "0".equals(m.group(2));
    }

    private boolean parseHazard(String line) {
        // The 2023 model reports the hazard switch in the global property change.
        // The shared CarValue ID in the lamp callbacks can also report position lights.
        Matcher hazard = HAZARD_CHANGE.matcher(line);
        if (!hazard.find()) return false;
        hazardOn = "1".equals(hazard.group(1));
        return true;
    }

    private void parseLights(String line, boolean allowLogHeadlight) {
        Matcher property = PROP.matcher(line);
        while (property.find()) {
            long id = number(property.group(1));
            float value = floatValue(property.group(2), Float.NaN);
            if (Float.isNaN(value)) continue;
            // Changan's lever values are 1 (released) and 2 (held). Unlike
            // the pulsing lamp status, the lever only changes once per action.
            if ((id == TURN_LEFT || id == TURN_RIGHT) && (value == 1f || value == 2f)) {
                if (id == TURN_LEFT) turnLeftOn = value == 2f;
                else turnRightOn = value == 2f;
            } else if (id == HEADLIGHT_SWITCH && (value == 0f || value == 1f)) {
                headlightSwitchKnown = true;
                headlightOn = value == 1f;
            }
        }
        if (!allowLogHeadlight || headlightSwitchKnown) return;
        Matcher value = KEY_VALUE.matcher(line);
        if (!value.find()) return;
        String token = value.group(2).toUpperCase(Locale.US);
        if (token.equals("ON") || token.equals("1") || token.equals("TRUE")) headlightOn = true;
        else if (token.equals("OFF") || token.equals("0") || token.equals("FALSE")) headlightOn = false;
    }

    private static String fanDirection(int value) {
        if (value == 1) return "吹面";
        if (value == 2) return "吹脚";
        if (value == 3) return "吹面+吹脚";
        if (value == 5) return "吹脚+除霜";
        return "风向" + value;
    }
    private static long number(String value) {
        try { return value.startsWith("0x") || value.startsWith("0X") ? Long.parseLong(value.substring(2), 16) : Long.parseLong(value); }
        catch (RuntimeException invalid) { return -1L; }
    }
    private static float floatValue(String value, float fallback) {
        try { return Float.parseFloat(value); } catch (RuntimeException invalid) { return fallback; }
    }
    private static int intValue(String value, int fallback) {
        try { return Integer.parseInt(value); } catch (RuntimeException invalid) { return fallback; }
    }

    private List<Events.Event> eventsFor(Snapshot before, Snapshot after, String previousConfirmedGear,
                                         long storeChange) {
        ArrayList<Events.Event> events = new ArrayList<Events.Event>();
        if (previousConfirmedGear != null && after.gear != null && !previousConfirmedGear.equals(after.gear))
            addEvent(events, Events.get("gear_" + after.gear.toLowerCase(Locale.US)));
        if (before.headlightOn != after.headlightOn && after.headlightOn != null)
            addEvent(events, Events.get(after.headlightOn ? "headlight_on" : "headlight_off"));
        if (before.turnLeftOn != after.turnLeftOn && Boolean.TRUE.equals(after.turnLeftOn))
            addEvent(events, Events.get("turn_left_on"));
        if (before.turnRightOn != after.turnRightOn && Boolean.TRUE.equals(after.turnRightOn))
            addEvent(events, Events.get("turn_right_on"));
        if (before.hazardOn != after.hazardOn && Boolean.TRUE.equals(after.hazardOn))
            addEvent(events, Events.get("hazard_on"));
        if (!Boolean.FALSE.equals(after.acOn)) {
            if (after.acTemperature != null && !after.acTemperature.equals(before.acTemperature))
                addEvent(events, Events.get("ac_temp"));
            // A steady native report sets the baseline silently. A later real
            // edge can still arrive with the same level if a step was missed.
            if (storeChange != -HVAC_FAN && after.acFan != null && (!after.acFan.equals(before.acFan)
                    || (storeChange == HVAC_FAN && !after.acFan.equals(lastFanEvent)))) {
                lastFanEvent = after.acFan;
                addEvent(events, Events.get("ac_fan"));
            }
        }
        return events;
    }
    private static void addEvent(List<Events.Event> events, Events.Event event) {
        if (event != null) events.add(event);
    }
    private static boolean same(Object a, Object b) { return a == null ? b == null : a.equals(b); }

    private Snapshot makeSnapshot() {
        return snapshotForSpeech(gear);
    }

    // A read-only copy. Speech must never update vehicle or reverse-assist state.
    synchronized Snapshot snapshotForSpeech(String reportedGear) {
        return new Snapshot(power, reportedGear, headlightOn, turnLeftOn, turnRightOn, hazardOn,
                climate.enabled, acAuto, acMode, climate.setPoint, climate.fan, updatedAt, climate);
    }

    private static boolean sameSnapshot(Snapshot first, Snapshot other) {
        return first.power == other.power && same(first.gear, other.gear)
                && same(first.headlightOn, other.headlightOn) && same(first.turnLeftOn, other.turnLeftOn)
                && same(first.turnRightOn, other.turnRightOn) && same(first.hazardOn, other.hazardOn)
                && same(first.acOn, other.acOn) && same(first.acAuto, other.acAuto)
                && same(first.acMode, other.acMode) && same(first.acTemperature, other.acTemperature)
                && same(first.acFan, other.acFan);
    }
}
