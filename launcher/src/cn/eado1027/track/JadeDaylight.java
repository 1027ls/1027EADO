package cn.eado1027.track;

import java.util.Calendar;
import java.util.TimeZone;

/** Local solar time for the weather icon. No UI theme, network or additional location request.
 * Equations: https://gml.noaa.gov/grad/solcalc/solareqns.PDF
 */
final class JadeDaylight {
    enum Phase { UNKNOWN, DAY, NIGHT }
    private final Calendar utc = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
    private long minute = Long.MIN_VALUE;
    private double lat, lon;
    private Phase phase = Phase.UNKNOWN;

    Phase at(long millis, double latitude, double longitude) {
        if (!(latitude >= -90 && latitude <= 90 && longitude >= -180 && longitude <= 180))
            return Phase.UNKNOWN;
        if (minute == millis/60000 && latitude == lat && longitude == lon) return phase;
        minute = millis/60000;
        lat = latitude;
        lon = longitude;
        utc.setTimeInMillis(millis);
        double minutes = utc.get(Calendar.HOUR_OF_DAY)*60 + utc.get(Calendar.MINUTE);
        double year = (utc.get(Calendar.DAY_OF_YEAR)-1 + minutes/1440 - .5)
                * (Math.PI*2 / utc.getActualMaximum(Calendar.DAY_OF_YEAR));
        double eq = 229.18 * (.000075 + .001868*Math.cos(year) - .032077*Math.sin(year)
                - .014615*Math.cos(2*year) - .040849*Math.sin(2*year));
        double decl = .006918 - .399912*Math.cos(year) + .070257*Math.sin(year)
                - .006758*Math.cos(2*year) + .000907*Math.sin(2*year)
                - .002697*Math.cos(3*year) + .00148*Math.sin(3*year);
        double ha = Math.toRadians((minutes + eq)/4 + longitude - 180);
        double phi = Math.toRadians(latitude);
        double altitude = Math.sin(phi)*Math.sin(decl) + Math.cos(phi)*Math.cos(decl)*Math.cos(ha);
        phase = altitude >= Math.sin(Math.toRadians(-.833)) ? Phase.DAY : Phase.NIGHT;
        return phase;
    }
}
