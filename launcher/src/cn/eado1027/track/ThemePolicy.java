package cn.eado1027.track;

/** Pure decisions and the verified qzm Changan car_mode mapping. */
public final class ThemePolicy {
    public static final int MODE_FOLLOW_HEADLIGHTS = 0;
    public static final int MODE_DAY = 1;
    public static final int MODE_NIGHT = 2;
    public static final int MODE_SYSTEM = 3;
    public static final String CHANGAN_CAR_MODE_KEY = "car_mode";

    public enum VehicleState { UNKNOWN, DAY, NIGHT }

    public static final class Decision {
        public final int mode;
        public final boolean night, vehicleSignalAvailable, awaitingVehicleSignal;
        private Decision(int mode, boolean night, boolean available, boolean awaiting) {
            this.mode = mode; this.night = night;
            vehicleSignalAvailable = available; awaitingVehicleSignal = awaiting;
        }
    }
    public static int normalizeMode(int mode) {
        return mode >= MODE_FOLLOW_HEADLIGHTS && mode <= MODE_SYSTEM
                ? mode : MODE_FOLLOW_HEADLIGHTS;
    }
    /** qzm Changan: 0 is night, 1 is day; missing/unexpected values stay unknown. */
    public static VehicleState fromChanganCarMode(int rawValue) {
        if (rawValue == 0) return VehicleState.NIGHT;
        if (rawValue == 1) return VehicleState.DAY;
        return VehicleState.UNKNOWN;
    }
    public static Decision resolve(int mode, VehicleState vehicle, boolean systemNight) {
        mode = normalizeMode(mode);
        if (vehicle == null) vehicle = VehicleState.UNKNOWN;
        boolean available = vehicle != VehicleState.UNKNOWN;
        boolean night = mode == MODE_NIGHT || (mode == MODE_SYSTEM && systemNight)
                || (mode == MODE_FOLLOW_HEADLIGHTS && vehicle == VehicleState.NIGHT);
        return new Decision(mode, night, available,
                mode == MODE_FOLLOW_HEADLIGHTS && !available);
    }
    private ThemePolicy() { }
}
