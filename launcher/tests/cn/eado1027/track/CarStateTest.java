package cn.eado1027.track;

public final class CarStateTest {
    public static void main(String[] args) {
        checkPower();
        checkSessionReset();
        checkNativeChanges();
        CarState state = new CarState();
        expect(null, state.apply("I/DefHal: R: Current_PowerStatus:OFF"));
        expect(null, state.apply("I/McuDataM: R: mculog:dsp_info:time=1, power=1, init=1"));
        expect(null, state.apply("I/DefHal: R: Current_PowerStatus:OFF"));
        expect("engine_start", state.apply("I/DefHal: R: Current_PowerStatus:ON"));
        expect(null, state.apply("I/McuDataM: R: mculog:dsp_info:time=2, power=0, init=1"));
        expect(null, state.apply("I/DefHal: R: Current_PowerStatus:UNKNOWN"));
        expect("engine_stop", state.apply("I/DefHal: R: Current_PowerStatus:OFF"));
        expect(null, state.apply(property("21400a36", "0", "1")));
        expect("turn_left_on", state.apply(property("21400a36", "0", "2")));
        expect(null, state.apply(property("21400a36", "0", "2")));
        expect(null, state.apply(property("21400a36", "0", "1")));
        expect("turn_left_on", state.apply(property("21400a36", "0", "2")));
        expect(null, state.apply(property("21400a38", "0", "1")));
        expect("turn_right_on", state.apply(property("21400a38", "0", "2")));
        expect(null, state.apply(property("21400a38", "0", "1")));
        expect("turn_right_on", state.apply(property("21400a38", "0", "2")));
        checkHazards();
        expect(null, state.setHeadlightFromVehicle(false, false));
        expect("headlight_on", state.apply(property("11400e10", "0", "1"), false));
        expect(null, state.setHeadlightFromVehicle(false, true));
        expect("headlight_off", state.apply(property("11400e10", "0", "0"), false));
        checkAcPower();
        checkManualBlower();
        checkBlowerDrive();
        checkClimateReadout();
        checkTemperatureRestore();
        checkPanelTemperature();
        checkAutomaticClimate();
        CarState.Update temperature = state.apply(property("15600503", "1", "29.0"));
        expect("ac_temp", temperature);
        if (temperature.after.acTemperature != 29f) throw new AssertionError("set temperature lost");
        expect("ac_fan", state.apply(property("15400514", "f", "3")));
        expect("door_front_right_open", state.apply(property("16400b00", "4", "2")));
        checkGear();
        System.out.println("CarStateTest passed");
    }

    private static void checkNativeChanges() {
        CarState s = new CarState();
        String left = "I/VehPropStore#2.4.0801(441): R: prop: 0x21400a36,Value new:0x2(2), old:0x1(1), aredId:0x0(0)";
        String right = left.replace("21400a36", "21400a38");
        String fan = "I/VehPropStore#2.4.0801(441): R: prop: 0x15400514,Value new:0x6(6), old:0x5(5), aredId:0xf(15)";
        expect(null, s.apply(left.replace("VehPropStore", "Other"), false, 950));
        expect(null, s.apply(left.replace("0x0(0)", "0x1(1)"), false, 960));
        expect(null, s.apply(left.replace("0x2(2)", "0x1(2)"), false, 970));
        expect("turn_left_on", s.apply(left, false, 1000));
        expect(null, s.apply(property("21400a36", "0", "2"), false, 1011));
        expect(null, s.apply(left, false, 1050));
        expect(null, s.apply(left.replace("old:0x1(1)", "old:0x2(2)"), false, 1900));
        expect("turn_left_on", s.apply(left, false, 2100)); // lost release
        expect(null, s.apply(left.replace("new:0x2(2)", "new:0x1(1)"), false, 2180));
        expect("turn_left_on", s.apply(property("21400a36", "0", "2"), false, 2210));
        expect(null, s.apply(left, false, 2250));
        expect("turn_right_on", s.apply(right, false, 3500));
        expect(null, s.apply(right.replace("old:0x1(1)", "old:0x2(2)"), false, 4500));
        expect("turn_right_on", s.apply(right, false, 5500));
        expect("hazard_on", s.apply(hazardChange(1, 0, 0), false, 6200));
        expect(null, s.apply(hazardChange(1, 0, 0), false, 6300));
        expect(null, s.apply(hazardChange(1, 1, 0), false, 7300));
        expect("hazard_on", s.apply(hazardChange(1, 0, 0), false, 7800));
        expect(null, s.apply(fan.replace("old:0x5(5)", "old:0x6(6)")));
        expect("ac_fan", s.apply(fan));
        expect(null, s.apply(property("15400514", "f", "6")));
        expect("door_rear_left_open", s.apply("D/CanManager: onDoorInfoChange area=16, state=2"));
        if (!s.closureOpen("door_rear_left_open") || s.closureOpen("door_front_left_open"))
            throw new AssertionError("wrong open door");
        s.apply("D/CanManager: onDoorInfoChange area=16, state=1");
        if (s.closureOpen("door_rear_left_open")) throw new AssertionError("door now closed");
        expect("window_open", s.apply("D/CanManager: onWindowInfoChange area=16, state=5"));
        if (!s.closureOpen("window_open")) throw new AssertionError("window");
        s.resetSession();
        if (s.closureOpen("window_open")) throw new AssertionError("stale window");
        expect("turn_left_on", s.apply(left, false, 8200));
    }

    private static void checkAutomaticClimate() {
        CarState s = new CarState();
        String autoOn = property("1540050a", "f", "2");
        String autoOff = property("1540050a", "f", "1");
        String compressorOff = property("15400505", "f", "1");
        String systemOff = property("15400510", "f", "3");
        String autoEdge = acChange(2, 1).replace("15400505", "1540050A");
        String offEdge = acChange(3, 2).replace("15400505", "15400510");
        expect(null, s.apply(autoOff));
        if (!Boolean.FALSE.equals(s.snapshot().acAuto)) throw new AssertionError("AUTO off decoded as on");
        expect(null, s.apply(compressorOff));
        expect(null, s.apply(autoOn.replace("Status=0", "Status=1")));
        expect(null, s.apply(autoOn.replace("0xf,", "0x4,")));
        expect(null, s.apply(autoOn.replace("Value=2", "Value=3")));
        climate(s, null, "--°C", "--档");
        expect("ac_on", s.apply(autoOn));
        expect(null, s.apply(autoEdge));
        expect(null, s.apply(compressorOff));
        expect(null, s.apply(acChange(1, 2)));
        climate(s, true, "--°C", "--档");
        if (!s.climateReading().automatic || !Boolean.TRUE.equals(s.snapshot().acAuto)) throw new AssertionError("AUTO missing");
        String temp = property("15600503", "1", "24.5");
        String fan = property("15400514", "f", "4");
        expect("ac_temp", s.apply(temp.replace("}", ", Timestamp=2000}")));
        expect("ac_fan", s.apply(fan));
        expect(null, s.apply(temp.replace("24.5", "17").replace("}", ", Timestamp=1000}")));
        expect(null, s.apply("I/HVAC: inside_temp=33.0 fan_speed=2"));
        expect(null, s.apply(property("15600503", "4", "30")));
        expect(null, s.apply(property("15400514", "1", "1")));
        climate(s,true,"24.5°C","4档");
        if (s.snapshot().acTemperature != 24.5f || s.snapshot().acFan != 4)
            throw new AssertionError("speech and panel disagree");
        expect(null, s.apply(fan.replace("Status=0", "Status=1")));
        expect(null, s.apply(temp.replace("Status=0", "Status=2")));
        if (s.snapshot().acTemperature != null || s.snapshot().acFan != null)
            throw new AssertionError("invalid values still queued");
        expect(null, s.apply(autoOff));
        climate(s,true,"--°C","--档");
        expect("ac_off", s.apply(offEdge));
        expect(null, s.apply(systemOff));
        climate(s,false,"--°C","--档");
        expect("ac_on", s.apply(autoEdge));
        expect(null, s.apply(autoOn));
        expect("ac_off", s.apply(systemOff));
        expect(null, s.apply(offEdge));
        expect(null, s.apply(property("15400514", "f", "0")));
        expect("ac_on", s.apply(autoOn.replace("0x1540050a", "356517130")));
        s.apply("I/DefHal#2.4.0801: R: Current_PowerStatus:OFF");
        climate(s,null,"--°C","--档");
        if (s.snapshot().acAuto != null || s.snapshot().acOn != null || s.snapshot().acFan != null)
            throw new AssertionError("power down left stale climate");
        expect(null, s.apply(autoOn)); // startup baseline
        climate(s,true,"--°C","--档");
        s.resetSession();
        expect("ac_on", s.apply(autoEdge));
        expect(null, s.apply(autoOn));
        s.resetSession();
        expect(null, s.apply(autoOff));
        expect("ac_on", s.apply(autoOn));
        s.resetSession();
        expect(null, s.apply(compressorOff, true, 1000));
        expect(null, s.apply(autoOff, true, 1010));
        expect("ac_on", s.apply(acChange(2, 1), true, 1100));
        expect(null, s.apply(autoEdge, true, 1150));
        expect(null, s.apply(autoOff, true, 2500));
        expect("ac_on", s.apply(autoOn, true, 4000));
        expect(null, s.apply(autoEdge, true, 4050));
        expect(null, s.apply(autoOn, true, 5000));
        System.out.println("Automatic HVAC: power, cycling, paired events, temperature, fan and restart passed");
    }

    private static void checkPanelTemperature() {
        CarState s = new CarState();
        String line = "I/SystemUI( 1396): mDriverTemp = > 25.5";
        CarState.SetPointHistory h = new CarState.SetPointHistory();
        h.observe(line, 5000);
        if (!s.restoreSetPoint(h, s.temperatureRevision())) throw new AssertionError("panel history");
        s.apply(property("15400514","f","4"));
        if (!"25.5°C".equals(s.climateReading().temperatureText)) throw new AssertionError("panel fan");
        s.observePanel(line.replace("mDriverTemp","temp").replace("25.5","30"));
        s.observePanel(line.replace("SystemUI","Other").replace("25.5","30"));
        if (!"25.5°C".equals(s.climateReading().temperatureText)) throw new AssertionError("wrong source");
        s.observePanel(line.replace("25.5","26"));
        if (!"26°C".equals(s.climateReading().temperatureText)) throw new AssertionError("panel live");
        expect("ac_temp",s.apply(property("15600503","1","26")));
        expect("ac_temp",s.apply(property("15600503","1","27")));
        if (!"27°C".equals(s.climateReading().temperatureText)) throw new AssertionError("live property");
        s.resetSession();
        long revision=s.temperatureRevision();
        s.observePanel(line.replace("25.5","24"));
        if (s.restoreSetPoint(h,revision)) throw new AssertionError("stale panel");
        s.apply("I/DefHal#2.4.0801: R: Current_PowerStatus:OFF");
        s.observePanel(line);
        if (s.climateReading().setPoint != null) throw new AssertionError("panel while off");
    }

    private static void checkTemperatureRestore() {
        CarState s = new CarState();
        CarState.SetPointHistory h = new CarState.SetPointHistory();
        String sample = property("15600503", "1", "25.5").replace("}", ", Timestamp=2000}");
        h.observe(sample, 3000);
        h.observe(sample.replace("0x1,", "0xf0,").replace("25.5","17").replace("2000","2100"), 3000);
        h.observe(sample.replace("25.5","19").replace("2000","1800"), 3000);
        long revision = s.temperatureRevision();
        s.apply(property("1540050a","f","2"));
        s.apply(property("15400514","f","1"));
        if (!s.restoreSetPoint(h, revision)) throw new AssertionError("missing set point");
        climate(s, true, "25.5°C", "1档");
        expect(null, s.apply(sample));
        expect("ac_temp", s.apply(sample.replace("25.5","26").replace("2000","2200")));
        if (s.restoreSetPoint(h,revision)) throw new AssertionError("overwrote live report");
        climate(s, true, "26°C", "1档");
        s.resetSession();
        if (s.restoreSetPoint(h,revision)) throw new AssertionError("previous session");
        revision = s.temperatureRevision();
        s.apply(property("15600503","1","-1"));
        if (s.restoreSetPoint(h,revision)) throw new AssertionError("invalid live sample");
        h.observe(sample.replace("25.5","-1").replace("2000","2400"), 3000);
        if (s.restoreSetPoint(h,s.temperatureRevision())) throw new AssertionError("invalid history");
        h = new CarState.SetPointHistory();
        h.observe(sample, 1000);
        h.observe(sample, CarState.SetPointHistory.WINDOW_MS * 1000000L + 3000);
        if (s.restoreSetPoint(h,s.temperatureRevision())) throw new AssertionError("expired history");
    }

    private static void checkClimateReadout() {
        CarState s = new CarState();
        climate(s, null, "--°C", "--档");
        s.apply("I/HVAC: inside_temp=33.0 fan_speed=2");
        s.apply(property("15600503", "4", "30"));
        s.apply(property("15400514", "1", "1"));
        climate(s, null, "--°C", "--档");
        String temp = property("15600503", "1", "23.5");
        s.apply(temp);
        String fan = "I/VehPropStore#2.4.0801(441): R: prop: 0x15400514,Value new:0x3(3), old:0x3(3), aredId:0xf(15)";
        expect(null, s.apply(fan));
        climate(s, true, "23.5°C", "3档");
        expect(null, s.apply(property("15400505", "f", "2")));
        climate(s, true, "23.5°C", "3档");
        s.apply("I/HVAC: inside_temp=17.0");
        climate(s, true, "23.5°C", "3档");
        s.apply(temp.replace("Status=0","Status=1"));
        s.apply(property("15400514", "f", "13"));
        climate(s, true, "--°C", "--档");
        s.apply(property("15600503","1","24").replace("0x15600503","358614275"));
        s.apply(property("15400514","f","0").replace("0x15400514","356517140"));
        climate(s, true, "24°C", "0档");
        s.apply(property("15400514", "f", "12"));
        climate(s, true, "24°C", "12档");
        expect(null,s.apply(acChange(1, 2)));
        climate(s, true, "24°C", "12档");
        expect("ac_off",s.apply(property("15400510", "f", "3")));
        if (!"空调关闭".equals(s.snapshot().climate.description)) throw new AssertionError("off display");
        expect("ac_on",s.apply(acChange(2, 1)));
        climate(s, true, "24°C", "--档");
        s.apply("I/DefHal#2.4.0801: R: Current_PowerStatus:OFF");
        climate(s, null, "--°C", "--档");
        s.apply(temp);
        s.resetSession();
        climate(s, null, "--°C", "--档");
    }

    private static void climate(CarState s, Boolean enabled, String temp, String fan) {
        CarState.Climate reading = s.snapshot().climate;
        if (reading.enabled != enabled || !temp.equals(reading.temperatureText) || !fan.equals(reading.fanText))
            throw new AssertionError("unexpected climate " + reading.description);
    }

    private static void checkBlowerDrive() {
        CarState s = new CarState();
        String fan = "I/VehPropStore#2.4.0801(441): R: prop: 0x15400514,Value new:0x1(1), old:0x0(0), aredId:0xf(15)";
        expect("ac_on",new CarState().apply(fan,true,900));
        s.apply(property("15400514","f","0"));
        s.apply(property("15400505","f","2"));
        s.apply(fan,true,1000);
        expect(null,s.apply(acChange(1,2),true,2522));
        if (!s.climateReading().blowing()) throw new AssertionError("A/C off with blower on");
        expect("ac_fan",s.apply(property("15400514","f","2"),true,6700));
        expect("ac_temp",s.apply(property("15600503","1","26.5"),true,8118));
        expect("ac_temp",s.apply(property("15600503","1","26.0"),true,9237));
        expect("ac_off",s.apply(property("15400514","f","0"),true,14495));
        expect("ac_on",s.apply(fan,true,16000));
        if (!s.climateReading().blowing() || s.snapshot().acTemperature!=26f)
            throw new AssertionError("manual restart must retain temperature");
    }

    private static void checkManualBlower() {
        String acOff = property("15400505","f","1");
        String acOn = property("15400505","f","2");
        String fan = property("15400514","f","4");
        String temp = property("15600503","1","25.5");
        String shutdown = property("15400510","f","3");
        String heartbeat = "I/VehPropStore#2.4.0801(441): R: prop: 0x15400514,Value new:0x4(4), old:0x4(4), aredId:0xf(15)";
        for (boolean compressorFirst : new boolean[]{true,false}) {
            CarState s = new CarState();
            if (compressorFirst) expect(null,s.apply(acOff));
            expect(null,s.apply(heartbeat));
            expect(null,s.apply(acOff));
            expect("ac_temp",s.apply(temp));
            climate(s,true,"25.5°C","4档");
            if (!s.climateReading().blowing()) throw new AssertionError("manual mode missing");
            expect(null,s.apply(acOn));
            if (s.climateReading().blowing()) throw new AssertionError("compressor active");
            expect(null,s.apply(acChange(1,2)));
            expect(null,s.apply(acOff));
            expect("ac_fan",s.apply(property("15400514","f","3")));
            climate(s,true,"25.5°C","3档");
            expect("ac_off",s.apply(shutdown));
            expect(null,s.apply(heartbeat));
            climate(s,false,"25.5°C","--档");
            expect("ac_on",s.apply(fan));
            climate(s,true,"25.5°C","4档");
            expect(null,s.apply(acOff));
            expect("ac_off",s.apply(property("15400514","f","0")));
            expect("ac_on",s.apply(fan));
            climate(s,true,"25.5°C","4档");
            s.apply("I/DefHal#2.4.0801: R: Current_PowerStatus:OFF");
            climate(s,null,"--°C","--档");
        }
        String wind = "I/SystemUI(1396): mHvacWindLevel = > 4";
        CarState s = new CarState();
        CarState.SetPointHistory history = new CarState.SetPointHistory();
        history.observePanelFan(wind,31000);
        history.observePanelFan(wind.replace("SystemUI","Other"),10);
        if (s.restoreFan(history,s.fanRevision())) throw new AssertionError("stale or unrelated fan");
        history.observePanelFan(wind,400);
        long revision=s.fanRevision();
        s.apply(acOff);
        if (!s.restoreFan(history,revision)) throw new AssertionError("fan not restored");
        s.observePanel("I/SystemUI(1396): mDriverTemp = > 25.5");
        if (!s.climateReading().blowing() || !"25.5°C".equals(s.climateReading().temperatureText))
            throw new AssertionError("panel-only HVAC");
        s.observePanel("I/SystemUI(1396): HvacController> onAirWindLevelChange mHvacWindLevel=2");
        if (s.restoreFan(history,revision)) throw new AssertionError("overwrote live fan");
        if (!"2档".equals(s.climateReading().fanText)) throw new AssertionError("panel level");
        s.observePanel(wind.replace("> 4","> 15"));
        if (!"2档".equals(s.climateReading().fanText)) throw new AssertionError("invalid level");
        s.apply(shutdown);
        s.observePanel(wind);
        if (s.climateReading().enabled != Boolean.FALSE) throw new AssertionError("off lost");
        s.observePanel("I/SystemUI(1396): HvacController> hvacEventCallback ID_HVAC_FAN_SPEED_ACK windLevel=3");
        if (!s.climateReading().blowing() || !"3档".equals(s.climateReading().fanText))
            throw new AssertionError("blower failed to resume without compressor");
        s.resetSession();
        if (s.restoreFan(history,revision)) throw new AssertionError("previous session");
        System.out.println("Manual HVAC: blower, A/C, AUTO, power off, restart and panel fallback passed");
    }

    private static void checkAcPower() {
        CarState state = new CarState();
        String on = property("15400505", "f", "2");
        String off = "onPropertyChange: CarValue{PropId=0x15400505, AreaId=0xf, Value=1, Status=0, Timestamp=1030783213206507}";
        String turnOn = acChange(2, 1);
        String turnOff = acChange(1, 2);
        expect(null, state.apply("I/ActivityManager(1058): print lowmem info Low on memory:...$30MB.airconditioner"));
        expect(null, state.apply("I/Launcher: 打开空调设置"));
        expect(null, state.apply("I/Climate: climate onCreate"));
        expect(null, state.apply("I/HVAC: 空调模式=COOL"));
        expect(null, state.apply("I/Car: aircondition 1"));
        expect(null, state.apply(on.replace("Status=0", "Status=1")));
        expect(null, state.apply(property("15400505", "1", "2")));
        expect(null, state.apply(turnOn.replace("VehPropStore", "Other")));
        expect(null, state.apply(turnOn.replace("0xf(15)", "0x1(1)")));
        expect(null, state.apply(turnOn.replace("0x2(2)", "0x2(1)")));
        expect(null, state.apply(acChange(2, 0)));
        if (state.snapshot().acOn != null) throw new AssertionError("unrelated line set HVAC power");

        expect(null, state.apply(on));
        if (!Boolean.TRUE.equals(state.snapshot().acOn)) throw new AssertionError("initial HVAC sample missing");
        expect(null, state.apply(on));
        expect(null, state.apply("I/Car: 空调关闭"));
        expect(null, state.apply(off));
        climate(state, null, "--°C", "--档");
        expect(null, state.apply(turnOff));
        expect("ac_on", state.apply(turnOn));
        expect(null, state.apply(on));
        expect(null, state.apply(turnOn));
        state.resetSession();
        if (state.snapshot().acOn != null) throw new AssertionError("stale HVAC power on reconnect");
        expect(null, state.apply(off));
        expect("ac_on", state.apply(on));

        state.resetSession();
        expect("ac_on", state.apply(turnOn));
        expect(null, state.apply(acChange(2, 2)));
        expect(null, state.apply(on));
        state.resetSession();
        expect(null, state.apply(turnOff));
        climate(state, null, "--°C", "--档");
        expect(null, state.apply(turnOff));
        state.resetSession();
        expect(null, state.apply(on));
        expect("ac_on", state.apply(turnOn));
        expect(null, state.apply(turnOn));
    }

    private static String acChange(int current, int previous) {
        return "I/VehPropStore#2.4.0801(441): R: prop: 0x15400505,Value new:0x" + current
                + "(" + current + "), old:0x" + previous + "(" + previous + "), aredId:0xf(15)";
    }

    private static void checkPower() {
        CarState state = new CarState();
        String stock = "I/DefHal#2.4.0801: R: Current_PowerStatus:";
        String mux = "mux_save_can_power_status, status=1";
        expectPower(state.apply(stock + "ACC"), CarState.Power.ACC, null, null);
        if (!state.snapshot().summary().contains("ACC") || state.snapshot().updatedAt == 0)
            throw new AssertionError("first ACC report missing from summary or timestamp");
        expectPower(state.apply(stock + "ON"), CarState.Power.ON, true, null);
        expectPower(state.apply(stock + "ACC"), CarState.Power.ACC, null, null);
        expectPower(state.apply(stock + "ACC"), CarState.Power.ACC, null, null);
        if (state.apply(mux).powerReport || state.apply("ignitionState=OFF").powerReport
                || state.snapshot().power != CarState.Power.ACC)
            throw new AssertionError("fallback replaced native ACC");
        expectPower(state.apply(stock + "ON"), CarState.Power.ON, true, null);
        expectPower(state.apply(stock + "UNKNOWN"), CarState.Power.UNKNOWN, null, null);
        expectPower(state.apply(stock + "ACC"), CarState.Power.ACC, null, null);
        expectPower(state.apply(stock + "OFF"), CarState.Power.OFF, false, "engine_stop");
        expectPower(state.apply(stock + "ACC"), CarState.Power.ACC, null, null);
        expectPower(state.apply(stock + "OFF"), CarState.Power.OFF, false, null);
        expectPower(state.apply(mux + ", " + stock + "[acc]"), CarState.Power.ACC, null, null);
        expectPower(state.apply(stock + "ON"), CarState.Power.ON, true, "engine_start");
        expectPower(state.apply(stock + "ON"), CarState.Power.ON, true, null);
    }

    private static void checkSessionReset() {
        CarState state = new CarState();
        state.apply("Current_PowerStatus:ON");
        state.apply(stockGear("R"));
        state.apply(hazardChange(0, 1, 0));
        state.resetSession();
        CarState.Snapshot reset = state.snapshot();
        if (reset.power != CarState.Power.UNKNOWN || reset.engineOn != null
                || reset.gear != null || reset.hazardOn != null)
            throw new AssertionError("vehicle state survived reconnection");
        expect(null, state.apply(stockGear("P")));
        expectPower(state.apply("Current_PowerStatus:OFF"), CarState.Power.OFF, false, null);
        state.apply("gear=D");
        state.resetSession();
        expect(null, state.apply("gear=R"));
        expectPower(state.apply("mux_save_can_power_status, status=1"), CarState.Power.ON, true, null);
        expectPower(state.apply("ignitionState=OFF"), CarState.Power.OFF, false, "engine_stop");
        expectPower(state.apply("Current_PowerStatus:ON"), CarState.Power.ON, true, null);
    }

    private static void expectPower(CarState.Update update, CarState.Power power, Boolean binary, String key) {
        if (update == null || !update.powerReport || update.after.power != power
                || update.after.engineOn != binary)
            throw new AssertionError("expected live power=" + power + ", binary=" + binary);
        String summary = update.after.summary();
        if (summary.contains("点火") || summary.contains("熄火"))
            throw new AssertionError("supply misidentified as ignition");
        expect(key, update);
    }

    private static void checkHazards() {
        CarState state = new CarState();
        expect(null, state.apply(property("2940341b", "0", "1")));
        expect(null, state.apply(property("11400e03", "0", "1")));
        expect(null, state.apply(hazardChange(1, 0, 1)));
        expect(null, state.apply(hazardChange(2, 0, 0)));
        expect(null, state.apply(hazardChange(0, 1, 0)));
        expect("hazard_on", state.apply(hazardChange(1, 0, 0)));
        expect(null, state.apply(property("2940341b", "0", "0")));
        expect(null, state.apply(hazardChange(1, 0, 0)));
        expect("headlight_on", state.apply(property("11400e10", "0", "1")));
        expect(null, state.apply(hazardChange(0, 1, 0)));
        expect("hazard_on", state.apply(hazardChange(1, 0, 0)));
    }

    private static String hazardChange(int current, int previous, int area) {
        return "I/DefHal: R: prop: 0x2940341b,Value new:0x" + current + "(" + current
                + "), old:0x" + previous + "(" + previous + "), aredId:0x" + area + "(" + area + ")";
    }

    private static void checkGear() {
        CarState state = new CarState();
        expect(null, state.apply("I/VehicleSource: R: Current_Gear:D"));
        expect(null, state.apply("I/OtaController: onGearChange mGearValue=0"));
        expectGear(null, state);
        expect(null, state.apply("I/DefHal#2.4.0801( 521): R: Current_Gear:P"));
        expectGear("P", state);
        expect(null, state.apply(stockGear("UNAVAILABLE")));
        expect(null, state.apply("I/CarService: onGearChange mGearValue=0"));
        expect(null, state.apply("I/OTA: gear 1"));
        expectGear(null, state);
        expect("gear_r", state.apply(stockGear("R")));
        expect(null, state.apply("I/CarService: onGearChange mGearValue=2"));
        expect(null, state.apply("I/OTA: getGearShiftPosition gear=2"));
        expectGear("R", state);
        expect(null, state.apply(stockGear("R")));
        expect(null, state.apply(stockGear("UNAVAILABLE")));
        expect(null, state.apply(stockGear("R")));
        expect("gear_n", state.apply(stockGear("N")));
        expect("gear_d", state.apply(stockGear("D")));
        expect("gear_p", state.apply(stockGear("P")));
        expectGear("P", state);

        CarState explicit = new CarState();
        expect(null, explicit.apply("gear=1"));
        expectGear(null, explicit);
        expect(null, explicit.apply("gear=D"));
        expect("gear_r", explicit.apply("gear=R"));
        expectGear("R", explicit);
    }

    private static String stockGear(String gear) { return "I/DefHal#2.4.0801: R: Current_Gear:" + gear; }

    private static void expectGear(String expected, CarState state) {
        String actual = state.snapshot().gear;
        if (expected == null ? actual != null : !expected.equals(actual))
            throw new AssertionError("expected gear=" + expected + ", actual=" + actual);
    }

    private static String property(String id, String area, String value) {
        return "I/Ps: CarValue{PropId=0x" + id + ", AreaId=0x" + area + ", Value=" + value + ", Status=0}";
    }

    private static void expect(String key, CarState.Update update) {
        String actual = update == null || update.event == null ? null : update.event.key;
        if (key == null ? actual != null : !key.equals(actual)) {
            throw new AssertionError("expected event=" + key + ", actual=" + actual);
        }
    }
}
