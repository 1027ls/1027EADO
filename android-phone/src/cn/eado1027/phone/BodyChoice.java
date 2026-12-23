package cn.eado1027.phone;

/** Local presentation only. No vehicle identifier is derived from a selection. */
final class BodyChoice {
    static final String[] KEYS={"standard","sport","suv","estate"};
    static String valid(String value) {
        for (String key:KEYS) if (key.equals(value)) return key;
        return "standard";
    }
    static String title(String value) {
        switch (valid(value)) {
            case "sport": return "运动轿跑";
            case "suv": return "都市 SUV";
            case "estate": return "旅行车";
            default: return "经典轿车";
        }
    }
}
