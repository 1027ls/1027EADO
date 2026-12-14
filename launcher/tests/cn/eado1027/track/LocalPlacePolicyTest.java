package cn.eado1027.track;

public final class LocalPlacePolicyTest {
    public static void main(String[] args) {
        check("甲市乙区中心路18号", LocalPlacePolicy.streetAddress(
                "甲市乙区中心路18号", "甲市", "乙区", "", "", ""));
        check("甲市 乙区 中心路18号", LocalPlacePolicy.streetAddress(
                "甲市乙区中心路", "甲市", "乙区", "中心路", "18", ""));
        check("甲市 乙区 中心路18号", LocalPlacePolicy.streetAddress(
                "", "甲市", "乙区", "中心路", "18号", ""));
        check("甲市 乙区 中心广场", LocalPlacePolicy.streetAddress(
                "", "甲市", "乙区", "", "", "中心广场"));
        check("", LocalPlacePolicy.streetAddress("甲市乙区城南街道", "甲市", "乙区", "城南街道", "", "乙区"));
        check("", LocalPlacePolicy.streetAddress("甲市乙区", "甲市", "乙区", "乙区", "", ""));
        check("中心路", LocalPlacePolicy.roadName(" 中心路 "));
        check("G107", LocalPlacePolicy.roadName("G107"));
        check("", LocalPlacePolicy.roadName("乙区附近"));
        check("", LocalPlacePolicy.roadName("核心街道"));
        check("", LocalPlacePolicy.roadName("无名道路"));
        check("", LocalPlacePolicy.roadName("12.3,45.6"));
        System.out.println("LocalPlacePolicyTest: 12 checks passed");
    }

    private static void check(String expected, String actual) {
        if (!expected.equals(actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }
}
