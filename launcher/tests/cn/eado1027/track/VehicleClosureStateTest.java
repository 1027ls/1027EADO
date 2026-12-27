package cn.eado1027.track;

import java.util.Objects;

final class VehicleClosureStateTest {
    public static void main(String[] args) {
        VehicleClosureState.Reminder timer = new VehicleClosureState.Reminder();
        if (timer.delay(null, 0) != -1 || timer.delay("door_front_left_open", 100) != 0
                || timer.delay("door_multiple_open", 200) != 2900
                || timer.delay("door_front_left_open", 3099) != 1
                || timer.delay("door_front_left_open", 3100) != 0
                || timer.delay("door_front_left_open", 6100) != 0
                || timer.delay(null, 6200) != -1 || timer.delay(null, 9200) != -1
                || timer.delay("door_rear_left_open", 9400) != 0) throw new AssertionError("door timer");
        for (String key : new String[]{"door_front_left_open","door_front_right_open","door_rear_left_open","door_rear_right_open","door_multiple_open"}) {
            if (!VehicleClosureState.doorEvent(key) || Events.get(key) == null
                    || !EventCaption.caution(Events.get(key))) throw new AssertionError(key);
        }
        if (VehicleClosureState.doorEvent("window_open") || VehicleClosureState.doorEvent("sunroof_open"))
            throw new AssertionError("window reminders must stay one-shot");
        VehicleClosureState closure = new VehicleClosureState();
        expect(null, closure.apply("D/CanManager: onDoorInfoChange area=0x10000000, state=2"));
        expect(null, closure.reminder());
        expect(null, closure.apply("D/CanManager: onDoorInfoChange area=536870912, state=2"));
        expect(null, closure.reminder());
        closure.apply("D/CanManager: onDoorInfoChange area=1, state=2");
        expect(null, closure.apply("I/Hal: CarValue{PropId=0x16400b00, AreaId=0x20000000, Value=2, Status=0}"));
        expect("door_front_left_open", closure.reminder());
        closure.apply("D/CanManager: onDoorInfoChange area=16, state=2");
        expect("door_multiple_open", closure.reminder());
        closure.reset();
        expect(null, closure.reminder());
        CarState car = new CarState();
        car.apply("I/DefHal: R: Current_PowerStatus:ON");
        car.apply("D/CanManager: onDoorInfoChange area=4, state=2");
        expect("door_front_right_open", car.doorReminder());
        car.apply("D/CanManager: onDoorInfoChange area=4, state=1");
        expect(null, car.doorReminder());
        car.apply("D/CanManager: onDoorInfoChange area=1, state=2");
        car.setDoorDetection(false);
        expect(null, car.doorReminder());
        car.apply("D/CanManager: onDoorInfoChange area=4, state=2");
        car.apply("I/Hal: CarValue{PropId=0x16400b00, AreaId=0x1, Value=2, Status=0}");
        expect(null, car.doorReminder());
        car.resetSession();
        car.apply("I/DefHal: R: Current_PowerStatus:ACC");
        car.apply("D/CanManager: onDoorInfoChange area=16, state=2");
        car.apply("D/CanManager: onWindowInfoChange area=16, state=3");
        if (!car.closureOpen("window_open")) throw new AssertionError("window lost");
        car.setDoorDetection(true);
        expect(null, car.doorReminder());
        car.apply("D/CanManager: onDoorInfoChange area=64, state=2");
        expect("door_rear_right_open", car.doorReminder());
        car.apply("I/DefHal: R: Current_PowerStatus:OFF");
        expect(null, car.doorReminder());
        car.apply("I/DefHal: R: Current_PowerStatus:ON");
        expect(null, car.doorReminder());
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
