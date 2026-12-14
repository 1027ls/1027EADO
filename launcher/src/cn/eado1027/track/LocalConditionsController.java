package cn.eado1027.track;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Foreground desktop conditions. Reuses fixes produced by navigation/track recording;
 * missing fixes permit one bounded foreground network fix, never active GPS or a service.
 * Does not retain location on disk.
 * All listeners run on the main looper. No account, VIN or device identifier is sent.
 */
public final class LocalConditionsController {
    public interface Listener { void onConditionsChanged(State state); }

    public static final class State {
        public final String locationLabel, weatherLabel, sourceLabel, sourceUrl, message, weatherStationLabel;
        public final String locationSourceLabel, locationSourceUrl;
        public final boolean locationAvailable, weatherAvailable, loading, locationApproximate;
        public final double latitude, longitude, temperatureC;
        public final long locationTimeMillis, weatherTimeMillis;
        private State(String location, WeatherParsingPolicy.Weather weather, Location fix,
                      boolean loading, String message, String locationSource, String locationUrl, boolean approximate) {
            this.locationLabel = location;
            this.locationSourceLabel = locationSource;
            this.locationSourceUrl = locationUrl;
            this.locationApproximate = approximate;
            this.weatherLabel = weather == null ? "暂无天气" : weather.label;
            this.locationAvailable = fix != null;
            this.weatherAvailable = weather != null;
            this.loading = loading;
            this.latitude = fix == null ? Double.NaN : fix.getLatitude();
            this.longitude = fix == null ? Double.NaN : fix.getLongitude();
            this.temperatureC = weather == null ? Double.NaN : weather.temperatureC;
            this.locationTimeMillis = fix == null ? 0L : fix.getTime();
            this.weatherTimeMillis = weather == null ? 0L : weather.timeMillis;
            this.sourceLabel = weather == null ? "暂无数据" : weather.sourceLabel;
            this.sourceUrl = weather == null ? "https://weather.cma.cn/" : weather.sourceUrl;
            this.weatherStationLabel = weather == null || weather.stationName.isEmpty() ? "" : weather.stationName + "气象站";
            this.message = message;
        }
    }

    private static final long DEADLINE_MS = 6000L;
    private static final long CMA_BUDGET_MS = 2200L;
    private static final String TAG = "EadoWeather";
    private static final long RETRY_MS = 2L * 60L * 1000L;
    private static final long GEO_CACHE_MS = 10L * 60L * 1000L;
    private static final double GEO_MOVE_METERS = 750.0;
    private static final long STREET_RETRY_MS = 30000L;
    private static final long STREET_CACHE_MS = 5L * 60L * 1000L;
    private static final long STREET_FIX_AGE_MS = 2L * 60L * 1000L;
    private static final float STREET_ACCURACY_METERS = 80f;
    private static final double STREET_MOVE_METERS = 65.0;
    private static final String AMAP_STATUS = "AUTONAVI_STANDARD_BROADCAST_SEND";
    private static final long ROAD_CACHE_MS = 40000L;
    private static final double ROAD_MOVE_METERS = 130.0;
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    // SynchronousQueue bounds both concurrency and queued work even if a vendor Geocoder blocks.
    private final ThreadPoolExecutor weatherWorker = worker("eado-weather");
    private final ThreadPoolExecutor geoWorker = worker("eado-geocoder");
    private final ScheduledThreadPoolExecutor deadlines = new ScheduledThreadPoolExecutor(1, threads("eado-conditions-deadline"));
    private Listener listener;
    private LocationManager manager;
    private Location fix;
    private final ForegroundLocationPolicy networkPolicy = new ForegroundLocationPolicy();
    private LocationListener networkListener;
    private Runnable networkTimeout;
    private boolean running, released, subscribed, mapReceiverRegistered;
    private long generation, weatherAttempt = -RETRY_MS, geoAttempt = -RETRY_MS;
    private Job weatherJob, geoJob;
    private WeatherCache weather;
    private GeoCache geo;
    private MapRoad mapRoad;
    private String mapRoadSource = "";
    private volatile List<CmaWeatherPolicy.Station> cmaStations;
    private String message = "";
    private volatile State state = new State("定位中", null, null, false, "", "", "", false);

    public LocalConditionsController(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
        this.deadlines.setKeepAliveTime(15L, TimeUnit.SECONDS);
        this.deadlines.allowCoreThreadTimeOut(true);
    }

    public State getState() { return state; }

    public void start() { onMain(new Runnable() { @Override public void run() {
        if (released) return;
        if (!running) { running = true; generation++; networkPolicy.start(); }
        refreshInternal();
        main.removeCallbacks(tick);
        main.postDelayed(tick, 60000L);
    } }); }

    /** Rechecks age/movement and permission; deliberately respects the cache and retry limits. */
    public void refresh() { onMain(new Runnable() { @Override public void run() {
        if (running && !released) refreshInternal();
    } }); }

    public void stop() { onMain(new Runnable() { @Override public void run() { stopInternal(); } }); }

    public void release() { onMain(new Runnable() { @Override public void run() {
        if (released) return;
        stopInternal();
        released = true;
        listener = null;
        weatherWorker.shutdownNow();
        geoWorker.shutdownNow();
        deadlines.shutdownNow();
    } }); }

    private void stopInternal() {
        running = false;
        generation++;
        networkPolicy.stop();
        main.removeCallbacks(tick);
        cancelNetworkFix();
        unsubscribe();
        unregisterMapReceiver();
        // A page/lifecycle cancellation is not a failed weather response. Let
        // the next visible session retry rather than suppressing it for 2 min.
        if (weatherJob != null) weatherAttempt = -RETRY_MS;
        cancel(weatherJob); cancel(geoJob);
        weatherJob = null; geoJob = null;
        // Keep bounded in-memory caches for a quick return to the desktop.
        publish(false);
    }

    private final Runnable tick = new Runnable() { @Override public void run() {
        if (!running || released) return;
        refreshInternal();
        main.postDelayed(this, 60000L);
    } };

    private final LocationListener passive = new LocationListener() {
        @Override public void onLocationChanged(Location location) {
            if (!running || released) return;
            if (accept(location)) { updateRequests(); publish(true); }
        }
        @Override public void onStatusChanged(String provider, int status, Bundle extras) { }
        @Override public void onProviderEnabled(String provider) { if (running) refreshInternal(); }
        @Override public void onProviderDisabled(String provider) { if (running) refreshInternal(); }
    };

    private void refreshInternal() {
        if (!hasPermission()) {
            cancelNetworkFix();
            unsubscribe(); fix = null;
            unregisterMapReceiver();
            cancel(weatherJob); cancel(geoJob); weatherJob = null; geoJob = null;
            message = "请在系统设置允许位置权限";
            publish(true); return;
        }
        message = "";
        registerMapReceiver();
        if (manager == null) manager = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
        if (manager != null) {
            if (!subscribed) try {
                manager.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, 30000L, 50f, passive, Looper.getMainLooper());
                subscribed = true;
            } catch (RuntimeException ignored) { }
            // getLastKnownLocation never starts a provider. It sees existing navigation/track fixes.
            for (String provider : new String[] {LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER,
                    LocationManager.NETWORK_PROVIDER, "fused"}) {
                try { accept(manager.getLastKnownLocation(provider)); }
                catch (RuntimeException ignored) { }
            }
        }
        if (!fresh(fix)) fix = null;
        requestNetworkFixIfNeeded();
        updateRequests();
        publish(true);
    }

    private boolean hasPermission() {
        return context.checkCallingOrSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || context.checkCallingOrSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean accept(Location value) {
        if (!fresh(value) || (fix != null && value.getElapsedRealtimeNanos() <= fix.getElapsedRealtimeNanos())) return false;
        fix = new Location(value);
        cancelNetworkFix();
        return true;
    }

    private void requestNetworkFixIfNeeded() {
        if (!running || released || manager == null || fresh(fix) || !hasPermission()) return;
        boolean enabled;
        try { enabled = manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER); }
        catch (RuntimeException ignored) { enabled = false; }
        if (!enabled) { message = "网络定位不可用，等待已有定位"; return; }
        long now = SystemClock.elapsedRealtime();
        if (!networkPolicy.mayRequest(now, true, false, enabled, networkListener != null)) return;
        networkPolicy.requested(now);
        final long session = generation;
        final LocationListener requested = new LocationListener() {
            private boolean current() { return running && !released && generation == session && networkListener == this; }
            @Override public void onLocationChanged(Location location) {
                if (!current()) return;
                cancelNetworkFix();
                if (!hasPermission()) { message = "请在系统设置允许位置权限"; publish(true); return; }
                if (accept(location)) { message = ""; updateRequests(); }
                else message = "网络定位尚无有效位置，等待定位";
                publish(true);
            }
            @Override public void onStatusChanged(String provider, int status, Bundle extras) { }
            @Override public void onProviderEnabled(String provider) { }
            @Override public void onProviderDisabled(String provider) {
                if (!current()) return;
                cancelNetworkFix(); message = "网络定位已关闭，等待已有定位"; publish(true);
            }
        };
        networkListener = requested;
        networkTimeout = new Runnable() { @Override public void run() {
            if (generation != session || networkListener != requested) return;
            cancelNetworkFix();
            if (running && !released) { message = "网络定位尚未返回，等待定位"; publish(true); }
        } };
        main.postDelayed(networkTimeout, ForegroundLocationPolicy.REQUEST_TIMEOUT_MS);
        try {
            // Registration is a local LocationManager call. No HTTP/geocoding runs on the UI thread.
            manager.requestSingleUpdate(LocationManager.NETWORK_PROVIDER, requested, Looper.getMainLooper());
            message = "正在获取网络位置";
        } catch (RuntimeException ignored) {
            cancelNetworkFix(); message = "网络定位暂不可用，等待已有定位";
        }
    }

    private void cancelNetworkFix() {
        LocationListener value = networkListener;
        networkListener = null;
        if (networkTimeout != null) main.removeCallbacks(networkTimeout);
        networkTimeout = null;
        if (value != null && manager != null) try { manager.removeUpdates(value); } catch (RuntimeException ignored) { }
    }

    private boolean fresh(Location value) {
        if (value == null || !WeatherParsingPolicy.validCoordinates(value.getLatitude(), value.getLongitude())
                || !value.hasAccuracy() || Float.isNaN(value.getAccuracy()) || Float.isInfinite(value.getAccuracy())
                || value.getAccuracy() < 0f || value.getAccuracy() > 10000f) return false;
        long elapsed = value.getElapsedRealtimeNanos() / 1000000L;
        long now = SystemClock.elapsedRealtime();
        return elapsed > 0 && elapsed <= now + 1000L && now - elapsed <= WeatherParsingPolicy.LOCATION_MAX_AGE_MS;
    }

    private void updateRequests() {
        if (!running || !fresh(fix)) return;
        long now = SystemClock.elapsedRealtime();
        boolean streetFix = streetQuality(fix, now);
        if ((!validGeo(now) || (streetFix && !validStreet(now))) && geoJob == null
                && now - geoAttempt >= (streetFix ? STREET_RETRY_MS : RETRY_MS)) requestGeo(now);
        if (!validWeather(now) && weatherJob == null && now - weatherAttempt >= RETRY_MS) requestWeather(now);
    }

    private boolean validGeo(long now) {
        return fix != null && geo != null && WeatherParsingPolicy.cacheValid(geo.elapsed, now, GEO_CACHE_MS,
                geo.lat, geo.lon, fix.getLatitude(), fix.getLongitude(), GEO_MOVE_METERS);
    }

    private boolean validStreet(long now) {
        return streetQuality(fix, now) && geo != null && !geo.street.isEmpty()
                && WeatherParsingPolicy.cacheValid(geo.elapsed, now, STREET_CACHE_MS,
                    geo.lat, geo.lon, fix.getLatitude(), fix.getLongitude(), STREET_MOVE_METERS);
    }

    private static boolean streetQuality(Location value, long now) {
        return value != null && value.hasAccuracy() && value.getAccuracy() > 0f
                && value.getAccuracy() <= STREET_ACCURACY_METERS
                && now - value.getElapsedRealtimeNanos() / 1000000L <= STREET_FIX_AGE_MS;
    }

    private void registerMapReceiver() {
        String selected = LauncherPreferences.mapPackage(context);
        if (!"com.autonavi.amapautolite".equals(selected) && !"com.autonavi.amapauto".equals(selected)) {
            unregisterMapReceiver();
            return;
        }
        if (!selected.equals(mapRoadSource)) {
            mapRoad = null;
            main.removeCallbacks(expireRoad);
            mapRoadSource = selected;
        }
        if (mapReceiverRegistered) return;
        IntentFilter filter = new IntentFilter(AMAP_STATUS);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(mapLocation, filter, Manifest.permission.ACCESS_FINE_LOCATION,
                        main, Context.RECEIVER_EXPORTED);
            } else context.registerReceiver(mapLocation, filter, Manifest.permission.ACCESS_FINE_LOCATION, main);
            mapReceiverRegistered = true;
        } catch (RuntimeException inaccessible) { /* Keep using Android location. */ }
    }

    private void unregisterMapReceiver() {
        if (mapReceiverRegistered) {
            try { context.unregisterReceiver(mapLocation); } catch (RuntimeException ignored) { }
            mapReceiverRegistered = false;
        }
        main.removeCallbacks(expireRoad);
        mapRoad = null;
        mapRoadSource = "";
    }

    private final BroadcastReceiver mapLocation = new BroadcastReceiver() {
        @Override public void onReceive(Context ignored, Intent event) {
            long now = SystemClock.elapsedRealtime();
            if (!running || released || event == null || !AMAP_STATUS.equals(event.getAction())
                    || !fresh(fix) || !streetQuality(fix, now)) return;
            int type = event.getIntExtra("KEY_TYPE", 0);
            if (type != 60021 && type != 10001) return;
            if (mapRoadSource.isEmpty()) return;
            if (Build.VERSION.SDK_INT >= 34) {
                String sender = getSentFromPackage();
                if (sender != null && !mapRoadSource.equals(sender)) return;
            }
            String road = LocalPlacePolicy.roadName(event.getStringExtra(type == 60021 ? "curRoadName" : "CUR_ROAD_NAME"));
            if (road.isEmpty()) return;
            boolean changed = !validMapRoad(now) || !road.equals(mapRoad.label);
            mapRoad = new MapRoad(now, fix, road);
            if (changed) {
                main.removeCallbacks(expireRoad);
                main.postDelayed(expireRoad, ROAD_CACHE_MS);
                publish(true);
            }
        }
    };

    private final Runnable expireRoad = new Runnable() { @Override public void run() {
        if (mapRoad == null || !running || released) return;
        long now = SystemClock.elapsedRealtime();
        if (validMapRoad(now)) main.postDelayed(this, Math.max(1L, ROAD_CACHE_MS - (now - mapRoad.elapsed)));
        else { mapRoad = null; publish(true); }
    } };

    private boolean validMapRoad(long now) {
        return streetQuality(fix, now) && mapRoad != null && WeatherParsingPolicy.cacheValid(mapRoad.elapsed,
                now, ROAD_CACHE_MS, mapRoad.lat, mapRoad.lon, fix.getLatitude(), fix.getLongitude(), ROAD_MOVE_METERS);
    }

    private boolean validWeather(long now) {
        return fix != null && weather != null && WeatherParsingPolicy.weatherTimeValid(weather.value.timeMillis, System.currentTimeMillis())
                && (weather.value.stationId.isEmpty() || (
                    WeatherParsingPolicy.distanceMeters(weather.value.stationLatitude, weather.value.stationLongitude,
                        fix.getLatitude(), fix.getLongitude()) <= CmaWeatherPolicy.MAX_STATION_DISTANCE_METERS
                    && !knownForeignCountry()))
                && WeatherParsingPolicy.cacheValid(weather.elapsed, now, WeatherParsingPolicy.WEATHER_CACHE_MS,
                weather.lat, weather.lon, fix.getLatitude(), fix.getLongitude(), WeatherParsingPolicy.WEATHER_MOVE_METERS);
    }

    private void requestWeather(long now) {
        weatherAttempt = now;
        final Job job = new Job(generation, fix, countryCode());
        weatherJob = job;
        try {
            job.deadline = deadline(job, true);
            job.future = weatherWorker.submit(new Runnable() { @Override public void run() {
                WeatherParsingPolicy.Weather value = null;
                try { value = download(job); }
                catch (Exception failed) {
                    if (!job.cancelled) Log.w(TAG, "weather request failed: " + failed.getClass().getSimpleName());
                }
                final WeatherParsingPolicy.Weather result = value;
                main.post(new Runnable() { @Override public void run() {
                    if (!current(job, true) || job.cancelled) return;
                    weatherJob = null; cancelDeadline(job);
                    if (result != null && fresh(fix) && distance(job) < WeatherParsingPolicy.WEATHER_MOVE_METERS)
                        weather = new WeatherCache(job, result);
                    else message = "天气服务暂不可用";
                    publish(true);
                } });
            } });
        } catch (RejectedExecutionException ignored) {
            cancel(job); weatherJob = null; message = "天气服务暂不可用";
        }
    }

    private void requestGeo(long now) {
        geoAttempt = now;
        final Job job = new Job(generation, fix, countryCode());
        final boolean streetFix = streetQuality(fix, now);
        geoJob = job;
        try {
            job.deadline = deadline(job, false);
            job.future = geoWorker.submit(new Runnable() { @Override public void run() {
                String area = "";
                String street = "";
                String country = "";
                try {
                    if (Geocoder.isPresent() && !job.cancelled) {
                        List<Address> addresses = new Geocoder(context, Locale.getDefault())
                                .getFromLocation(job.lat, job.lon, streetFix ? 3 : 1);
                        if (addresses != null && !addresses.isEmpty()) {
                            for (Address address : addresses) {
                                if (address == null) continue;
                                if (area.isEmpty()) area = areaLabel(address);
                                if (country.isEmpty() && address.getCountryCode() != null) country = address.getCountryCode();
                                if (streetFix && closeAddress(job, address)) street = streetLabel(address);
                                if (!street.isEmpty()) break;
                            }
                        }
                    }
                } catch (Exception ignored) { }
                final String areaName = area;
                final String streetName = street;
                final String countryCode = country;
                main.post(new Runnable() { @Override public void run() {
                    if (!current(job, false) || job.cancelled) return;
                    geoJob = null; cancelDeadline(job);
                    double movement = distance(job);
                    if ((!areaName.isEmpty() || !streetName.isEmpty() || !countryCode.isEmpty())
                            && fresh(fix) && movement < GEO_MOVE_METERS) {
                        String currentStreet = movement < STREET_MOVE_METERS ? streetName : "";
                        geo = new GeoCache(job, areaName, currentStreet, countryCode);
                    }
                    publish(true);
                } });
            } });
        } catch (RejectedExecutionException ignored) { cancel(job); geoJob = null; }
    }

    private ScheduledFuture<?> deadline(final Job job, final boolean isWeather) {
        return deadlines.schedule(new Runnable() { @Override public void run() {
            job.cancelled = true;
            Future<?> future = job.future;
            if (future != null) future.cancel(true);
            main.post(new Runnable() { @Override public void run() {
                if (!current(job, isWeather)) return;
                if (isWeather) { weatherJob = null; message = "天气服务连接超时"; }
                else geoJob = null;
                publish(true);
            } });
            close(job);
        } }, DEADLINE_MS, TimeUnit.MILLISECONDS);
    }

    private WeatherParsingPolicy.Weather download(Job job) throws IOException {
        CmaWeatherPolicy.Station station = null;
        try { station = CmaWeatherPolicy.nearest(stations(), job.lat, job.lon, job.countryCode); }
        catch (IOException unavailable) { Log.w(TAG, "station table unavailable; using forecast source"); }
        if (station != null) {
            try {
                // Leave most of the shared six-second deadline for the fallback.
                // An HTTP 200 with missing/stale observations is also a failure.
                String query = "https://weather.cma.cn/api/weather/view?stationid="
                        + URLEncoder.encode(station.id, "UTF-8");
                String json = downloadJson(job, query, true);
                WeatherParsingPolicy.Weather result = CmaWeatherPolicy.parseResponse(json, station, System.currentTimeMillis());
                if (result != null) return result;
                Log.i(TAG, "CMA observation unavailable or stale; trying forecast source");
            } catch (IOException unavailable) {
                if (job.cancelled) throw unavailable;
                Log.i(TAG, "CMA request unavailable; trying forecast source");
            }
        }
        // Keep the real device coordinates local to station selection first.
        // The existing worldwide fallback receives only three decimal places.
        String query = String.format(Locale.US, "https://api.open-meteo.com/v1/forecast?latitude=%.3f&longitude=%.3f"
                + "&current=temperature_2m,weather_code&temperature_unit=celsius&timeformat=unixtime&timezone=GMT", job.lat, job.lon);
        WeatherParsingPolicy.Weather result = WeatherParsingPolicy.parseResponse(
                downloadJson(job, query, false), System.currentTimeMillis());
        if (result != null) Log.i(TAG, "forecast weather received");
        return result;
    }

    private String downloadJson(Job job, String query, boolean cma) throws IOException {
        HttpURLConnection connection = null;
        long attemptEnd = Math.min(job.expiresElapsed,
                SystemClock.elapsedRealtime() + (cma ? CMA_BUDGET_MS : DEADLINE_MS));
        try {
            int remaining = remaining(job, attemptEnd);
            connection = (HttpURLConnection) new URL(query).openConnection();
            job.connection = connection;
            if (job.cancelled) throw new IOException("cancelled");
            connection.setConnectTimeout(cma ? Math.min(1000, remaining) : remaining);
            connection.setReadTimeout(cma ? Math.min(1000, remaining) : remaining);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestProperty("Accept", "application/json");
            if (cma) {
                // CMA's public web-widget route rejects generic non-browser agents (observed 403).
                // Fixed compatibility headers contain no user/device identifier or credentials.
                connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/100.0 Mobile Safari/537.36");
                connection.setRequestProperty("Referer", "https://weather.cma.cn/");
            }
            int status = connection.getResponseCode();
            remaining(job, attemptEnd);
            if (status != 200 || connection.getContentLength() > 65536) throw new IOException("response " + status);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            InputStream input = connection.getInputStream();
            try {
                byte[] buffer = new byte[4096];
                int count;
                while (true) {
                    connection.setReadTimeout(remaining(job, attemptEnd));
                    count = input.read(buffer);
                    if (count == -1) break;
                    remaining(job, attemptEnd);
                    if (bytes.size() + count > 65536) throw new IOException("large");
                    bytes.write(buffer, 0, count);
                }
            } finally { input.close(); }
            return new String(bytes.toByteArray(), UTF8);
        } finally {
            if (connection != null) connection.disconnect();
            if (job.connection == connection) job.connection = null;
        }
    }

    private static int remaining(Job job, long attemptEnd) throws IOException {
        if (job.cancelled || Thread.currentThread().isInterrupted()) throw new IOException("cancelled");
        long remaining = Math.min(job.expiresElapsed, attemptEnd) - SystemClock.elapsedRealtime();
        if (remaining <= 0) throw new java.net.SocketTimeoutException("weather deadline");
        return (int) Math.min(Integer.MAX_VALUE, remaining);
    }

    private boolean current(Job job, boolean isWeather) {
        return running && !released && generation == job.generation && (isWeather ? weatherJob : geoJob) == job;
    }
    private double distance(Job job) {
        return fix == null ? Double.POSITIVE_INFINITY : WeatherParsingPolicy.distanceMeters(job.lat, job.lon, fix.getLatitude(), fix.getLongitude());
    }

    private void publish(boolean notify) {
        long now = SystemClock.elapsedRealtime();
        Location location = fresh(fix) ? fix : null;
        boolean street = location != null && validStreet(now);
        boolean mapStreet = !street && location != null && validMapRoad(now);
        boolean area = location != null && validGeo(now) && !geo.area.isEmpty();
        String locationLabel = location == null ? "定位中" : street ? geo.street
                : mapStreet ? mapRoad.label : area ? geo.area + " · 暂无道路" : "已定位 · 暂无地址";
        boolean approximate = location != null && !street && !mapStreet;
        state = new State(locationLabel, location != null && validWeather(now) ? weather.value : null,
                location, running && (weatherJob != null || geoJob != null || networkListener != null), message,
                location == null ? "" : mapStreet ? "高德车机地图" : street || area ? "Android 地理编码服务" : "系统定位",
                "", approximate);
        if (notify && running && !released && listener != null) listener.onConditionsChanged(state);
    }

    private void unsubscribe() {
        if (subscribed && manager != null) try { manager.removeUpdates(passive); } catch (RuntimeException ignored) { }
        subscribed = false;
    }
    private void cancel(final Job job) {
        if (job == null) return;
        job.cancelled = true;
        cancelDeadline(job);
        if (job.future != null) job.future.cancel(true);
        // disconnect can involve vendor network code; keep it off the UI thread.
        try { deadlines.execute(new Runnable() { @Override public void run() { close(job); } }); }
        catch (RejectedExecutionException ignored) { }
    }
    private static void cancelDeadline(Job job) { if (job.deadline != null) job.deadline.cancel(false); }
    private static void close(Job job) { HttpURLConnection value = job.connection; if (value != null) value.disconnect(); }
    private synchronized List<CmaWeatherPolicy.Station> stations() throws IOException {
        if (cmaStations != null) return cmaStations;
        int id = context.getResources().getIdentifier("cma_stations", "raw", context.getPackageName());
        if (id == 0) throw new IOException("station resource missing");
        InputStream input = context.getResources().openRawResource(id);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try {
            byte[] buffer = new byte[4096]; int count;
            while ((count = input.read(buffer)) != -1) {
                if (output.size() + count > 512 * 1024) throw new IOException("station resource too large");
                output.write(buffer, 0, count);
            }
        } finally { input.close(); }
        List<CmaWeatherPolicy.Station> values = CmaWeatherPolicy.parseStations(new String(output.toByteArray(), UTF8));
        if (values.isEmpty()) throw new IOException("station resource invalid");
        cmaStations = values;
        return values;
    }
    private String countryCode() {
        return geo != null && fix != null && WeatherParsingPolicy.cacheValid(geo.elapsed, SystemClock.elapsedRealtime(), GEO_CACHE_MS,
                geo.lat, geo.lon, fix.getLatitude(), fix.getLongitude(), 50000.0) ? geo.countryCode : "";
    }
    private boolean knownForeignCountry() {
        String country = countryCode();
        return !country.isEmpty() && !"CN".equalsIgnoreCase(country) && !"HK".equalsIgnoreCase(country)
                && !"MO".equalsIgnoreCase(country) && !"TW".equalsIgnoreCase(country);
    }
    private void onMain(Runnable action) { if (Looper.myLooper() == main.getLooper()) action.run(); else main.post(action); }
    private static String areaLabel(Address address) {
        String area = LocalPlacePolicy.join(address.getLocality(), address.getSubLocality());
        return area.isEmpty() ? LocalPlacePolicy.join(address.getAdminArea(), address.getSubAdminArea()) : area;
    }
    private static String streetLabel(Address address) {
        String formatted = address.getMaxAddressLineIndex() >= 0 ? address.getAddressLine(0) : "";
        String road = address.getThoroughfare(), number = address.getSubThoroughfare(), premises = address.getPremises();
        if (premises == null && LocalPlacePolicy.looksDetailed(address.getFeatureName())) premises = address.getFeatureName();
        String locality = address.getLocality() == null ? address.getAdminArea() : address.getLocality();
        String district = address.getSubLocality() == null ? address.getSubAdminArea() : address.getSubLocality();
        return LocalPlacePolicy.streetAddress(formatted, locality, district, road, number, premises);
    }
    private static boolean closeAddress(Job job, Address address) {
        return !address.hasLatitude() || !address.hasLongitude() || WeatherParsingPolicy.distanceMeters(
                job.lat, job.lon, address.getLatitude(), address.getLongitude()) <= 140.0;
    }
    private static ThreadPoolExecutor worker(String name) {
        return new ThreadPoolExecutor(0, 1, 15L, TimeUnit.SECONDS, new SynchronousQueue<Runnable>(), threads(name));
    }
    private static ThreadFactory threads(final String name) { return new ThreadFactory() {
        @Override public Thread newThread(Runnable task) { Thread thread = new Thread(task, name); thread.setDaemon(true); return thread; }
    }; }
    private static final class Job {
        final long generation; final double lat, lon; final String countryCode;
        final long expiresElapsed = SystemClock.elapsedRealtime() + DEADLINE_MS;
        volatile boolean cancelled;
        volatile HttpURLConnection connection;
        volatile Future<?> future;
        ScheduledFuture<?> deadline;
        Job(long generation, Location location, String countryCode) {
            this.generation = generation; lat = location.getLatitude(); lon = location.getLongitude(); this.countryCode = countryCode;
        }
    }
    private static final class WeatherCache {
        final double lat, lon; final long elapsed; final WeatherParsingPolicy.Weather value;
        WeatherCache(Job job, WeatherParsingPolicy.Weather value) { lat = job.lat; lon = job.lon; elapsed = SystemClock.elapsedRealtime(); this.value = value; }
    }
    private static final class GeoCache {
        final double lat, lon; final long elapsed; final String area, street, countryCode;
        GeoCache(Job job, String area, String street, String countryCode) {
            lat = job.lat; lon = job.lon; elapsed = SystemClock.elapsedRealtime();
            this.area = area; this.street = street; this.countryCode = countryCode;
        }
    }
    private static final class MapRoad {
        final long elapsed; final double lat, lon; final String label;
        MapRoad(long elapsed, Location fix, String label) {
            this.elapsed = elapsed; lat = fix.getLatitude(); lon = fix.getLongitude(); this.label = label;
        }
    }
}
