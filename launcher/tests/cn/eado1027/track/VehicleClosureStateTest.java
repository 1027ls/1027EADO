package cn.eado1027.track;

import java.util.Objects;

final class VehicleClosureStateTest {
    public static void main(String[] args) {
        VehicleClosureState closure = new VehicleClosureState();
        expect(null, closure.apply("D/CanManager: onDoorInfoChange area=1, state=1"));
        expect("door_front_left_open", closure.apply("D/CanManager: onDoorInfoChange area=1, state=2"));
        expect(null, closure.apply("D/CanManager: onDoorInfoChange area=1, state=2"));
        expect(null, closure.apply("D/CanManager: onDoorInfoChange area=1, state=1"));
        expect("door_front_left_open", closure.apply("D/CanManager: onDoorInfoChange area=1, state=2"));
        expect(null, closure.apply("D/CanManager: onDoorInfoChange area=128, state=2"));
        expect(null, closure.apply("D/CanManager: onDoorInfoChange area=5, state=2"));
        expect("door_front_right_open", closure.apply("I/Hal: CarValue{PropId=0x16400b00, AreaId=0x4, Value=2, Status=0}"));
        expect(null, closure.apply("D/CanManager: onDoorInfoChange area=4, state=2"));
        expect(null, closure.apply("I/Hal: CarValue{PropId=0x16400b00, AreaId=0x4, Value=1, Status=1}"));
        expect(null, closure.apply("I/Hal: CarValue{PropId=0x16400b00, AreaId=0x4, Value=2}"));
        expect(null, closure.apply("I/Hal: CarValue{PropId=0x16400b00, AreaId=0x4, Value=1, Status=0}"));
        expect("door_front_right_open", closure.apply("I/Hal: CarValue{PropId=0x16400b00, AreaId=0x4, Value=2}"));
        expect(null, closure.apply("I/Hal: CarValue{PropId=0x16400b00, AreaId=0x10, Value=255}"));
        expect("door_rear_left_open", closure.apply("I/Hal: CarValue{PropId=0x16400b00, AreaId=0x10, Value=2, Status=0}"));
        expect("door_rear_right_open", closure.apply("D/CanManager: onDoorInfoChange area=64, state=2"));

        expect("window_open", closure.apply("D/CanManager: onWindowInfoChange area=16, state=3"));
        expect(null, closure.apply("D/CanManager: onWindowInfoChange area=16, state=95"));
        expect(null, closure.apply("D/CanManager: onWindowInfoChange area=16, state=0"));
        expect("window_open", closure.apply("I/Hal: CarValue{PropId=0x13400bc0, AreaId=0x10, Value=[40]}"));
        expect("window_open", closure.apply("I/Hal: CarPropertyValue{mPropertyId=322964416, mAreaId=64, mStatus=0, mValue=1}"));
        expect(null, closure.apply("I/Hal: CarValue{PropId=0x13400bc1, AreaId=0x100, Value=1}"));
        expect(null, closure.apply("I/Hal: CarValue{PropId=0x13400bc0, AreaId=0x20, Value=100}"));

        expect(null, closure.apply("I/Hal: CarValue{PropId=0x21703451, Value=[0, 0, 0, 0, 127, 0]}"));
        expect("sunroof_open", closure.apply("I/Hal: CarValue{PropId=0x21703451, Value=[1, 56, 1, 1, 127, 0]}"));
        expect(null, closure.apply("I/Hal: CarValue{PropId=0x21703451, Value=[1, 100, 0, 1, 127, 0]}"));
        expect(null, closure.apply("I/Hal: CarValue{PropId=0x21703451, Value=[0, 22, 2, 1, 127, 0]}"));
        expect(null, closure.apply("I/Hal: CarValue{PropId=0x21703451, Value=[0, 0, 0, 0, 127, 0]}"));
        expect("sunroof_open", closure.apply("I/Hal: CarValue{PropId=0x21703451, Value=[0, 85, 1, 1, 127, 0]}"));
        expect(null, closure.apply("I/Hal: CarValue{PropId=0x21703451, Value=[0, 255, 1]}"));
        System.out.println("车辆开闭状态测试通过");
    }

    private static void expect(String expected, String actual) {
        if (!Objects.equals(expected, actual)) throw new AssertionError(expected + " != " + actual);
    }
}
