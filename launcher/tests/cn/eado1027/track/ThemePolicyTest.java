package cn.eado1027.track;

public final class ThemePolicyTest {
    private static int checks;
    public static void main(String[] args) {
        check("car_mode".equals(ThemePolicy.CHANGAN_CAR_MODE_KEY),
                "uses the loaded qzm setting, not another firmware's key");
        check(ThemePolicy.fromChanganCarMode(0) == ThemePolicy.VehicleState.NIGHT,
                "qzm Changan zero selects the same boolean as explicit night");
        check(ThemePolicy.fromChanganCarMode(1) == ThemePolicy.VehicleState.DAY,
                "qzm Changan one selects the same boolean as explicit day");
        for (int raw : new int[]{-1, -2, 2, 16, 32, Integer.MIN_VALUE, Integer.MAX_VALUE}) {
            ThemePolicy.VehicleState value = ThemePolicy.fromChanganCarMode(raw);
            check(value == ThemePolicy.VehicleState.UNKNOWN, "unsupported values stay unknown");
            ThemePolicy.Decision result = ThemePolicy.resolve(ThemePolicy.MODE_FOLLOW_HEADLIGHTS,
                    value, true);
            check(!result.night && !result.vehicleSignalAvailable && result.awaitingVehicleSignal,
                    "invalid/missing car signal stays white even when Android is dark");
        }
        for (ThemePolicy.VehicleState signal : ThemePolicy.VehicleState.values()) {
            for (boolean system : new boolean[]{false, true}) {
                check(!ThemePolicy.resolve(ThemePolicy.MODE_DAY, signal, system).night,
                        "manual day overrides all sources");
                check(ThemePolicy.resolve(ThemePolicy.MODE_NIGHT, signal, system).night,
                        "manual night overrides all sources");
                check(ThemePolicy.resolve(ThemePolicy.MODE_SYSTEM, signal, system).night == system,
                        "only explicit system mode follows Android appearance");
                ThemePolicy.Decision follow = ThemePolicy.resolve(ThemePolicy.MODE_FOLLOW_HEADLIGHTS,
                        signal, system);
                check(follow.night == (signal == ThemePolicy.VehicleState.NIGHT),
                        "headlight mode follows the verified Changan signal");
                check(follow.vehicleSignalAvailable == (signal != ThemePolicy.VehicleState.UNKNOWN),
                        "availability never comes from phone appearance");
            }
        }
        int[] values = {-1, 1, 0, 0, 1, 2, -1, 0};
        boolean[] nights = {false, false, true, true, false, false, false, true};
        for (int i = 0; i < values.length; i++) {
            ThemePolicy.Decision result = ThemePolicy.resolve(ThemePolicy.MODE_FOLLOW_HEADLIGHTS,
                    ThemePolicy.fromChanganCarMode(values[i]), i % 2 == 0);
            check(result.night == nights[i], "each new reading replaces the previous state");
        }
        check(ThemePolicy.resolve(99, null, true).mode == ThemePolicy.MODE_FOLLOW_HEADLIGHTS,
                "corrupt stored mode returns to headlight-follow default");
        check(!ThemePolicy.resolve(-1, null, true).night,
                "missing saved mode and signal cannot select night");
        check(ThemePolicy.resolve(ThemePolicy.MODE_NIGHT,
                ThemePolicy.fromChanganCarMode(1), false).night, "manual night ignores car day");
        check(!ThemePolicy.resolve(ThemePolicy.MODE_DAY,
                ThemePolicy.fromChanganCarMode(0), true).night, "manual white ignores car night");
        System.out.println("ThemePolicyTest passed: " + checks + " checks");
    }
    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }
}
