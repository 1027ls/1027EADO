package cn.eado1027.track;

import java.util.Calendar;
import java.util.TimeZone;
import static cn.eado1027.track.JadeDaylight.Phase.*;

public final class JadeDaylightTest {
    private static long utc(int month,int hour) {
        Calendar t=Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        t.clear(); t.set(2026,month-1,21,hour,45); return t.getTimeInMillis();
    }
    public static void main(String[] args) {
        JadeDaylight d = new JadeDaylight();
        if (d.at(utc(12,2),38,114)!=DAY || d.at(utc(12,14),38,114)!=NIGHT
                || d.at(utc(12,10),38,114)!=NIGHT || d.at(utc(6,10),38,114)!=DAY
                || d.at(utc(6,10),38,-114)!=NIGHT || d.at(utc(6,10),Double.NaN,114)!=UNKNOWN
                || d.at(utc(6,10),38,114)!=DAY || d.at(utc(12,14),89,0)!=NIGHT
                || d.at(utc(6,14),89,0)!=DAY) throw new AssertionError();
        System.out.println("Daylight: local time, seasons, longitude, polar day and missing fix passed");
    }
}
