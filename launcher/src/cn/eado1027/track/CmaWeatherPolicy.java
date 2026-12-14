package cn.eado1027.track;

import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import org.json.JSONArray;
import org.json.JSONObject;

/** Pure parsing of CMA's public widget weather and the bundled static station coordinates. */
public final class CmaWeatherPolicy {
    public static final double MAX_STATION_DISTANCE_METERS = 150000.0;
    public static final class Station {
        public final String id, name;
        public final double latitude, longitude;
        private Station(String id, String name, double latitude, double longitude) {
            this.id = id; this.name = name; this.latitude = latitude; this.longitude = longitude;
        }
    }
    private CmaWeatherPolicy() { }

    public static List<Station> parseStations(String json) {
        if (json == null || json.length() > 512 * 1024) return Collections.emptyList();
        try {
            JSONArray rows = new JSONObject(json).optJSONArray("stations");
            if (rows == null || rows.length() > 4096) return Collections.emptyList();
            List<Station> stations = new ArrayList<Station>();
            Set<String> ids = new HashSet<String>();
            for (int index = 0; index < rows.length(); index++) {
                JSONObject row = rows.optJSONObject(index);
                if (row == null) continue;
                String id = text(row, "id");
                String name = text(row, "name");
                double latitude = number(row, "latitude"), longitude = number(row, "longitude");
                if (!id.matches("[A-Za-z0-9_-]{1,32}") || name.isEmpty() || name.length() > 64
                        || !WeatherParsingPolicy.validCoordinates(latitude, longitude) || !ids.add(id)) continue;
                stations.add(new Station(id, name, latitude, longitude));
            }
            return Collections.unmodifiableList(stations);
        } catch (Exception ignored) { return Collections.emptyList(); }
    }

    /** Geographic range is only a coverage prefilter, not a statement of national boundaries.
     * The real safeguard is a known CN geocoder country (when available) and <=150km to a CMA station.
     */
    public static Station nearest(List<Station> stations, double latitude, double longitude, String countryCode) {
        if (!WeatherParsingPolicy.validCoordinates(latitude, longitude) || stations == null
                || latitude < 3 || latitude > 54 || longitude < 73 || longitude > 136
                || (countryCode != null && !countryCode.isEmpty() && !"CN".equalsIgnoreCase(countryCode)
                    && !"HK".equalsIgnoreCase(countryCode) && !"MO".equalsIgnoreCase(countryCode)
                    && !"TW".equalsIgnoreCase(countryCode))) return null;
        Station nearest = null;
        double best = MAX_STATION_DISTANCE_METERS;
        for (Station station : stations) {
            double distance = WeatherParsingPolicy.distanceMeters(latitude, longitude, station.latitude, station.longitude);
            if (distance <= best) { best = distance; nearest = station; }
        }
        return nearest;
    }

    public static WeatherParsingPolicy.Weather parseResponse(String json, Station station, long nowMillis) {
        if (json == null || json.length() > 65536 || station == null) return null;
        try {
            JSONObject root = new JSONObject(json);
            if (number(root, "code") != 0.0) return null;
            JSONObject data = root.optJSONObject("data");
            if (data == null) return null;
            JSONObject location = data.optJSONObject("location"), now = data.optJSONObject("now");
            if (location == null || now == null || !station.id.equals(text(location, "id"))
                    || number(location, "timezone") != 8.0
                    || WeatherParsingPolicy.distanceMeters(station.latitude, station.longitude,
                        number(location, "latitude"), number(location, "longitude")) > 5000.0) return null;
            double temperature = number(now, "temperature");
            if (Double.isNaN(temperature) || Double.isInfinite(temperature) || temperature >= 9999
                    || temperature < -100 || temperature > 70) return null;
            long time = parseShanghaiTime(text(data, "lastUpdate"));
            if (!WeatherParsingPolicy.weatherTimeValid(time, nowMillis)) return null;
            String forecast = "";
            JSONArray daily = data.optJSONArray("daily");
            JSONObject today = daily == null ? null : daily.optJSONObject(0);
            SimpleDateFormat date = new SimpleDateFormat("yyyy/MM/dd", Locale.US);
            date.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
            if (today != null && date.format(new Date(nowMillis)).equals(text(today, "date"))) {
                String day = forecastText(text(today, "dayText")), night = forecastText(text(today, "nightText"));
                if (!day.isEmpty() && !night.isEmpty()) forecast = day.equals(night) ? day : day + "转" + night;
            }
            return WeatherParsingPolicy.cmaWeather(temperature, time, forecast, station.id, station.name,
                    station.latitude, station.longitude);
        } catch (Exception ignored) { return null; }
    }

    public static long parseShanghaiTime(String text) {
        if (text == null || !text.matches("[0-9]{4}/[0-9]{2}/[0-9]{2} [0-9]{2}:[0-9]{2}")) return 0L;
        SimpleDateFormat format = new SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
        format.setLenient(false);
        ParsePosition position = new ParsePosition(0);
        Date value = format.parse(text, position);
        return value != null && position.getIndex() == text.length() ? value.getTime() : 0L;
    }
    private static String forecastText(String value) { return value.matches("[\u4e00-\u9fff]{1,16}") ? value : ""; }
    private static String text(JSONObject object, String key) {
        Object value = object.opt(key); return value instanceof String ? ((String) value).trim() : "";
    }
    private static double number(JSONObject object, String key) {
        Object value = object.opt(key); return value instanceof Number ? ((Number) value).doubleValue() : Double.NaN;
    }
}
