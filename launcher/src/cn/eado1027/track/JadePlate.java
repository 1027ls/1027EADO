package cn.eado1027.track;

/** Display preference only. Never a vehicle identifier for remote commands. */
final class JadePlate {
    static final String PREF = "jade-studio-plate";
    static final String REGIONS = "京津冀晋蒙辽吉黑沪苏浙皖闽赣鲁豫鄂湘粤桂琼渝川贵云藏陕甘青宁新";
    static final String LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ";
    static final String KEYS = "1234567890" + LETTERS;

    static boolean accepts(int index, char key) {
        if (index < 0 || index >= 8) return false;
        return (index == 0 ? REGIONS : index == 1 ? LETTERS : KEYS).indexOf(key) >= 0;
    }

    static boolean valid(String value) {
        if (value == null || (value.length() != 7 && value.length() != 8)) return false;
        for (int i = 0; i < value.length(); i++)
            if (!accepts(i, value.charAt(i))) return false;
        return true;
    }

    static String format(String value) {
        return value.length() < 3 ? value : value.substring(0,2) + "·" + value.substring(2);
    }
}
