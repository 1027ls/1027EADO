package cn.eado1027.track;

public final class CarStateTest {
    public static void main(String[] args) {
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
        expect("ac_on", state.apply(property("15400505", "f", "2")));
        expect("ac_off", state.apply(property("15400505", "f", "1")));
        expect("ac_on", state.apply(property("15400505", "f", "2")));
        CarState.Update temperature = state.apply(property("15600503", "1", "29.0"));
        expect("ac_temp", temperature);
        if (temperature.after.acTemperature != 29f) throw new AssertionError("set temperature lost");
        expect("door_front_right_open", state.apply(property("16400b00", "4", "2")));
        checkGear();
        System.out.println("CarStateTest passed");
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
