package cn.eado1027.track;

import java.util.Locale;
import org.json.JSONObject;

/** Android-free validation and cache policy for the public Open-Meteo current response. */
public final class WeatherParsingPolicy {
    public static final long WEATHER_CACHE_MS = 20L * 60L * 1000L;
    public static final long LOCATION_MAX_AGE_MS = 10L * 60L * 1000L;
    public static final long WEATHER_MAX_AGE_MS = 90L * 60L * 1000L;
    public static final double WEATHER_MOVE_METERS = 10000.0;
    private static final int MAX_JSON_CHARS = 65536;

    public static final class Weather {
        public final double temperatureC;
        public final int code;
        public final long timeMillis;
        public final String label, sourceLabel, sourceUrl, stationId, stationName;
        public final double stationLatitude, stationLongitude;
        private Weather(double temperature, int code, long time) {
            this(temperature, code, time, (description(code).isEmpty() ? "气温" : description(code)) + " "
                    + String.format(Locale.CHINA, "%.0f°C", temperature), "Open-Meteo", "https://open-meteo.com/", "", "", Double.NaN, Double.NaN);
        }
        private Weather(double temperature, int code, long time, String label, String source,
                        String sourceUrl, String stationId, String stationName, double stationLatitude, double stationLongitude) {
            this.temperatureC = temperature; this.code = code; this.timeMillis = time;
            this.label = label; this.sourceLabel = source; this.sourceUrl = sourceUrl;
            this.stationId = stationId; this.stationName = stationName;
            this.stationLatitude = stationLatitude; this.stationLongitude = stationLongitude;
        }
    }

    static Weather cmaWeather(double temperature, long time, String forecast, String stationId, String stationName,
                              double stationLatitude, double stationLongitude) {
        String label = (forecast.isEmpty() ? "气温" : "今日" + forecast) + " "
                + String.format(Locale.CHINA, "%.0f°C", temperature);
        // CMA dayCode is NOT a WMO code. The real-time response provides temperature,
        // while any phenomenon text here is explicitly labelled as today's forecast.
        return new Weather(temperature, -1, time, label, "中国气象局", "https://weather.cma.cn/", stationId, stationName,
                stationLatitude, stationLongitude);
    }

    private WeatherParsingPolicy() { }

    public static Weather parseResponse(String json, long nowMillis) {
        if (json == null || json.length() == 0 || json.length() > MAX_JSON_CHARS) return null;
        try {
            JSONObject root = new JSONObject(json);
            if (root.optBoolean("error", false)) return null;
            JSONObject units = root.optJSONObject("current_units");
            JSONObject current = root.optJSONObject("current");
            if (units == null || current == null || !"°C".equals(units.optString("temperature_2m"))
                    || !"unixtime".equals(units.optString("time"))) return null;
            double temperature = number(current, "temperature_2m");
            double code = number(current, "weather_code");
            double seconds = number(current, "time");
            if (!finite(temperature) || temperature < -100.0 || temperature > 70.0
                    || !finite(code) || code != Math.rint(code) || code < 0 || code > 999
                    || !finite(seconds) || seconds != Math.rint(seconds)
                    || seconds <= 0 || seconds > Long.MAX_VALUE / 1000L) return null;
            long time = (long) seconds * 1000L;
            if (!weatherTimeValid(time, nowMillis)) return null;
            return new Weather(temperature, (int) code, time);
        } catch (Exception ignored) { return null; }
    }

    public static boolean weatherTimeValid(long time, long now) {
        return time > 0 && now > 0 && time <= now + 15L * 60L * 1000L
                && time >= now - WEATHER_MAX_AGE_MS;
    }

    public static boolean validCoordinates(double latitude, double longitude) {
        return finite(latitude) && finite(longitude) && latitude >= -90.0 && latitude <= 90.0
                && longitude >= -180.0 && longitude <= 180.0;
    }

    public static boolean cacheValid(long fetchedElapsed, long nowElapsed, long ttl,
                                     double lat, double lon, double newLat, double newLon, double radius) {
        return fetchedElapsed >= 0 && nowElapsed >= fetchedElapsed && nowElapsed - fetchedElapsed < ttl
                && distanceMeters(lat, lon, newLat, newLon) < radius;
    }

    public static double distanceMeters(double latitude, double longitude, double otherLat, double otherLon) {
        if (!validCoordinates(latitude, longitude) || !validCoordinates(otherLat, otherLon)) return Double.POSITIVE_INFINITY;
        double deltaLat = Math.toRadians(otherLat - latitude);
        double deltaLon = Math.toRadians(otherLon - longitude);
        double a = Math.sin(deltaLat / 2) * Math.sin(deltaLat / 2)
                + Math.cos(Math.toRadians(latitude)) * Math.cos(Math.toRadians(otherLat))
                * Math.sin(deltaLon / 2) * Math.sin(deltaLon / 2);
        return 6371000.0 * 2.0 * Math.asin(Math.sqrt(Math.max(0.0, Math.min(1.0, a))));
    }

    public static String description(int code) {
        switch (code) {
            case 0: return "晴";
            case 1: return "晴间多云";
            case 2: return "多云";
            case 3: return "阴";
            case 45: return "雾";
            case 48: return "雾凇";
            case 51: return "小毛毛雨";
            case 53: return "毛毛雨";
            case 55: return "较强毛毛雨";
            case 56: return "轻冻毛毛雨";
            case 57: return "冻毛毛雨";
            case 61: return "小雨";
            case 63: return "中雨";
            case 65: return "大雨";
            case 66: return "轻冻雨";
            case 67: return "冻雨";
            case 71: return "小雪";
            case 73: return "中雪";
            case 75: return "大雪";
            case 77: return "雪粒";
            case 80: return "小阵雨";
            case 81: return "阵雨";
            case 82: return "强阵雨";
            case 85: return "小阵雪";
            case 86: return "强阵雪";
            case 95: return "雷雨";
            case 96: return "雷雨伴小冰雹";
            case 97: return "强雷雨";
            case 99: return "雷雨伴冰雹";
            default: return "";
        }
    }

    private static double number(JSONObject object, String key) {
        Object value = object.opt(key);
        return value instanceof Number ? ((Number) value).doubleValue() : Double.NaN;
    }
    private static boolean finite(double value) { return !Double.isNaN(value) && !Double.isInfinite(value); }
}
