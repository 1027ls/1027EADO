package cn.eado1027.track;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Display values come from a single Amap widget update. Never extrapolate a turn. */
final class JadeRoute {
    static String place(String road, String fallback) {
        String value = clean(road);
        if (value.isEmpty()) value = clean(fallback);
        return value;
    }

    static String distinctRoad(String street, String location) {
        String road = clean(street);
        if (road.isEmpty() || clean(location).contains(road)) return "";
        return road;
    }

    private static String clean(String value) {
        if (value == null) return "";
        String s = value.trim().replace("暂无道路","").replace("暂无地址","").replace("未知道路","")
                .replaceAll("[ ·，,丨|/]+$", "").trim();
        return s.isEmpty() || s.equals("定位中") || s.startsWith("无名") || s.contains("定位已关闭")
                || s.contains("未授权") || s.contains("等待定位") || s.equals("--") ? "" : s;
    }

    static String summary(String day, String hour, String minute, String remaining, long now) {
        if (remaining == null || remaining.trim().isEmpty() || remaining.contains("--")) return "";
        int d = part(day, "天"), h = part(hour, "小时"), m = part(minute,"分钟");
        if (d < 0 || h < 0 || m < 0 || h > 99 || m > 59 || d > 30) return "";
        int total = d*1440 + h*60 + m;
        if (total == 0) return "";
        String duration = (d > 0 ? d + "天" : "") + (h > 0 ? h + "小时" : "")
                + (m > 0 ? m + "分钟" : "");
        Date arrival = new Date(now + total * 60000L);
        SimpleDateFormat dayFmt = new SimpleDateFormat("yyyyMMdd",Locale.CHINA);
        boolean sameDay = dayFmt.format(arrival).equals(dayFmt.format(new Date(now)));
        String eta = new SimpleDateFormat(sameDay ? "HH:mm" : "M月d日 HH:mm",Locale.CHINA).format(arrival);
        return duration + "   |   " + remaining.trim() + "   |   " + eta + " 到达";
    }
    private static int part(String text, String unit) {
        if (text == null || text.trim().isEmpty()) return 0;
        String s = text.trim();
        if (s.endsWith(unit)) s = s.substring(0,s.length()-unit.length()).trim();
        return s.matches("[0-9]{1,2}") ? Integer.parseInt(s) : -1;
    }
}
