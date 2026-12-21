package cn.eado1027.track;

import java.util.Calendar;

public final class JadeRouteTest {
    public static void main(String[] args) {
        Calendar c = Calendar.getInstance();
        c.clear();
        c.set(2026,11,21,9,16);
        long now = c.getTimeInMillis();
        eq("18分钟   |   9.6 公里   |   09:34 到达", JadeRoute.summary("","","18","9.6 公里",now));
        eq("1小时2分钟   |   65 公里   |   10:18 到达", JadeRoute.summary("","1","02","65 公里",now));
        eq("", JadeRoute.summary("","","","19 公里",now));
        eq("", JadeRoute.summary("","","--","19 公里",now));
        eq("", JadeRoute.summary("","","18","-- 公里",now));
        eq("", JadeRoute.summary("","","99","22 公里",now));
        eq("", JadeRoute.summary("","","00","19 公里",now));
        c.set(2026,11,31,23,45);
        eq("25分钟   |   15 公里   |   1月1日 00:10 到达",JadeRoute.summary("","","25","15 公里",c.getTimeInMillis()));
        eq("滨江路", JadeRoute.place("滨江路","城区"));
        eq("城区", JadeRoute.place("暂无道路","城区 · 暂无道路"));
        eq("", JadeRoute.place("","定位中"));
        eq("",JadeRoute.distinctRoad("滨江路","城区 滨江路"));
        eq("滨江路",JadeRoute.distinctRoad("滨江路","城区"));
        eq("已定位",JadeRoute.place("已定位 · 暂无地址",""));
        System.out.println("JadeRouteTest: 14 checks passed");
    }
    private static void eq(String expected, String actual) {
        if (!expected.equals(actual)) throw new AssertionError(expected+" != "+actual);
    }
}
