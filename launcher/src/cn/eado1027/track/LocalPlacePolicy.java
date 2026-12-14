package cn.eado1027.track;

/** Formats provider-supplied addresses and distinguishes roads from administrative names. */
public final class LocalPlacePolicy {
    private LocalPlacePolicy() { }

    public static String streetAddress(String fullAddress, String locality, String district,
                                       String street, String number, String premises) {
        String full = clean(fullAddress);
        String city = clean(locality);
        String area = clean(district);
        String road = clean(street);
        String door = clean(number);
        String place = clean(premises);
        if (isArea(road, city, area) || road.endsWith("街道办事处")) road = "";
        if (isArea(place, city, area) || place.equals(road)) place = "";
        if (!full.isEmpty() && (looksDetailed(full) || (!road.isEmpty() && full.contains(road))
                || (!place.isEmpty() && full.contains(place)))
                && (door.isEmpty() || full.contains(door))) return full;

        String detail = road;
        if (!road.isEmpty() && !door.isEmpty() && !road.contains(door)) {
            if (road.matches(".*[\\p{IsHan}].*")) {
                detail += door.matches("[0-9]+(?:[-－][0-9]+)?") ? door + "号" : door;
            } else detail = door + " " + road;
        }
        if (!place.isEmpty() && !detail.contains(place)) detail = join(detail, place);
        return detail.isEmpty() ? "" : join(join(city, area), detail);
    }

    public static boolean looksDetailed(String value) {
        String address = clean(value);
        if (address.isEmpty()) return false;
        // A residential subdistrict is an administrative name. Look for an
        // actual road, lane, house number, crossing or premises instead.
        return address.replace("街道办事处", "").replace("街道", "")
                .matches(".*(?:大道|大街|胡同|交叉口|[路街巷弄]|[0-9]+号|小区|大厦|广场|工业园)(?:.*)");
    }

    public static String roadName(String value) {
        String road = clean(value);
        if (road.isEmpty() || road.length() > 60 || road.startsWith("无名") || road.startsWith("未知道路")
                || road.startsWith("当前位置") || road.endsWith("街道") || road.endsWith("附近")) return "";
        return looksDetailed(road) || road.endsWith("高速") || road.endsWith("大桥") || road.endsWith("隧道")
                || road.matches("[GgSsXxYy][0-9]{1,5}(?:[国省县乡]道)?") ? road : "";
    }

    public static String join(String left, String right) {
        String a = clean(left), b = clean(right);
        if (a.isEmpty() || b.contains(a)) return b;
        if (b.isEmpty() || a.contains(b)) return a;
        return a + " " + b;
    }

    private static boolean isArea(String value, String city, String district) {
        return value.isEmpty() || value.equals(city) || value.equals(district) || value.endsWith("街道");
    }

    private static String clean(String value) {
        if (value == null) return "";
        String normalized = value.replaceAll("[\\p{Cntrl}]", " ").replaceAll("\\s+", " ").trim();
        if (normalized.length() > 100 || "[]".equals(normalized)
                || "null".equalsIgnoreCase(normalized) || "未知".equals(normalized)) return "";
        return normalized;
    }

}
