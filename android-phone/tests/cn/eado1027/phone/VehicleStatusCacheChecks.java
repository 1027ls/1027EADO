package cn.eado1027.phone;

import android.content.Context;
import android.content.ContextWrapper;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/** Temporary files and synthetic identities in the no-INTERNET test UID only. */
public final class VehicleStatusCacheChecks {
    private static int checks;
    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }
    private static JSONObject identity(String phone, String car) throws Exception {
        return new JSONObject().put("phone", phone).put("carId", car).put("token", "synthetic-offline-token");
    }
    private static void write(File file, String value) throws Exception {
        try (FileOutputStream stream = new FileOutputStream(file)) { stream.write(value.getBytes(StandardCharsets.UTF_8)); }
    }
    private static void remember(CloudVehicleClient client, long generation, JSONObject data) throws Exception {
        Method method = CloudVehicleClient.class.getDeclaredMethod("rememberStatus", long.class, JSONObject.class);
        method.setAccessible(true);
        try { method.invoke(client, generation, data); }
        catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof IOException) throw (IOException) failure.getCause();
            throw new AssertionError(failure.getCause());
        }
    }
    public static String run(Context context) throws Exception {
        if (!"cn.eado1027.phone.offlinechecks".equals(context.getPackageName())) throw new AssertionError("isolated cache checks required");
        checks = 0;
        File directory = new File(context.getNoBackupFilesDir(), "status-cache-checks-" + System.nanoTime());
        if (!directory.mkdir()) throw new AssertionError("cannot create temporary cache directory");
        File disk = new File(directory, "cloud-vehicle-status.json");
        try {
            JSONObject accountA = identity("13800000000", "offline-car-a"), accountB = identity("13900000000", "offline-car-a");
            String a = AirTargetStore.scope(accountA), b = AirTargetStore.scope(accountB), carB = AirTargetStore.scope(identity("13800000000", "offline-car-b"));
            VehicleStatusCache cache = new VehicleStatusCache(directory);
            JSONObject real = new JSONObject().put("remainingFuel", 0).put("terminalTime", "2020-01-01 00:00:00")
                    .put("nested", new JSONObject().put("pressure", 230));
            check(cache.save(a, real, 1001), "nonempty verified-shaped reading persisted");
            real.getJSONObject("nested").put("pressure", 999);
            check(cache.read(a).getJSONObject("nested").getInt("pressure") == 230, "writer cannot mutate cached nested data");
            JSONObject returned = cache.read(a); returned.getJSONObject("nested").put("pressure", 888);
            check(cache.read(a).getJSONObject("nested").getInt("pressure") == 230, "reader receives a deep defensive copy");
            VehicleStatusCache restarted = new VehicleStatusCache(directory);
            check(restarted.read(a).getInt("remainingFuel") == 0 && restarted.fetchedAt(a) == 1001
                    && "2020-01-01 00:00:00".equals(restarted.read(a).getString("terminalTime")), "restart keeps original zero, report time and fetch time");
            check(restarted.read(b) == null && restarted.read(carB) == null && restarted.fetchedAt(b) == 0, "account and car cannot read another scope");
            check(cache.save(b, new JSONObject().put("remainingFuel", 40), 2002) && cache.read(a) == null && cache.fetchedAt(a) == 0,
                    "single file keeps only the newly saved scope");
            StringBuilder tooLarge = new StringBuilder(); for (int i = 0; i < VehicleStatusCache.MAX_BYTES; i++) tooLarge.append('x');
            check(!cache.save(a, new JSONObject().put("oversized", tooLarge.toString()), 3003)
                    && cache.fetchedAt(b) == 2002 && cache.read(b).getInt("remainingFuel") == 40, "oversized write preserves old reading and its timestamp");
            check(!cache.save(b, new JSONObject(), 4004) && cache.fetchedAt(b) == 2002, "empty reading does not create false freshness");
            write(disk, "{malformed");
            VehicleStatusCache malformed = new VehicleStatusCache(directory);
            check(malformed.read(a) == null && malformed.fetchedAt(a) == 0 && !disk.exists(), "malformed cache is discarded safely");
            write(disk, tooLarge.append('x').toString());
            check(new VehicleStatusCache(directory).read(a) == null && !disk.exists(), "oversized disk data is rejected with a bounded read");
            write(disk, new JSONObject().put("version", 1).put("scope", a).put("fetchedAt", "1001").put("data", new JSONObject().put("fuel", 1)).toString());
            check(new VehicleStatusCache(directory).read(a) == null, "invalid metadata does not become a valid reading");

            Context sandbox = new ContextWrapper(context) {
                @Override public Context getApplicationContext() { return this; }
                @Override public File getNoBackupFilesDir() { return directory; }
            };
            CloudVehicleClient client = new CloudVehicleClient(sandbox);
            check(client.cachedStatus() == null && client.cachedStatusFetchedAt() == 0, "missing session cannot expose a disk cache");
            Field session = CloudVehicleClient.class.getDeclaredField("session"); session.setAccessible(true); session.set(client, accountA);
            long oldGeneration = client.sessionGeneration();
            remember(client, oldGeneration, new JSONObject().put("remainingFuel", 10));
            long fetched = client.cachedStatusFetchedAt();
            check(client.cachedStatus().getInt("remainingFuel") == 10 && fetched > 0, "client publishes only the current session scope");
            session.set(client, accountB);
            check(client.cachedStatus() == null && client.cachedStatusFetchedAt() == 0, "session identity is checked at each cache read");
            session.set(client, accountA); client.logout();
            check(client.cachedStatus() == null && client.cachedStatusFetchedAt() == 0 && !disk.exists(), "expired or logged-out session clears cached data");
            session.set(client, accountA);
            remember(client, client.sessionGeneration(), new JSONObject().put("remainingFuel", 20));
            boolean staleRejected = false;
            try { remember(client, oldGeneration, new JSONObject().put("remainingFuel", 99)); }
            catch (CloudVehicleClient.SessionChangedException expected) { staleRejected = true; }
            check(staleRejected && client.cachedStatus().getInt("remainingFuel") == 20, "old asynchronous result cannot overwrite a newer session cache");
            session.set(client, identity("13800000000", ""));
            check(client.cachedStatus() == null && client.cachedStatusFetchedAt() == 0, "unselected vehicle cannot read last car's cache");
        } finally {
            File[] files = directory.listFiles(); if (files != null) for (File file : files) file.delete();
            directory.delete();
        }
        return checks + " vehicle status cache checks passed";
    }
}
