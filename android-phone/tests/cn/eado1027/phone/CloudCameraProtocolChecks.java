package cn.eado1027.phone;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** Synthetic media responses and fake image transport only; never accesses a vehicle. */
public final class CloudCameraProtocolChecks {
    private static int checks;
    private interface Checked { void run() throws Exception; }
    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }
    private static void rejects(Checked operation, String message) throws Exception {
        checks++;
        try { operation.run(); }
        catch (IOException expected) { return; }
        throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        checks = 0;
        grouping();
        imageTransport();
        System.out.println(checks + " camera protocol checks passed");
    }

    private static JSONObject photo(String id, String task, String direction, String time) throws Exception {
        JSONObject row = new JSONObject().put("id", id).put("name", "offline_camera_20261208_" + direction + "_image.jpg")
                .put("time", time).put("thumbnail", "https://media.changan.com.cn/offline-thumb.jpg")
                .put("url", "https://media.changan.com.cn/offline-image.jpg");
        if (task != null) row.put("task_id", task);
        return row;
    }

    private static void grouping() throws Exception {
        JSONArray raw = new JSONArray()
                .put(photo("right", "capture-new", "P", "2026-12-08 11:00:00.0"))
                .put(photo("rear", "capture-new", "R", "2026-12-08 11:00:00.0"))
                .put(photo("front", "capture-new", "F", "2026-12-08 11:00:00.0"))
                .put(photo("left", "capture-new", "D", "2026-12-08 11:00:00.0"))
                .put(photo("unknown", "capture-new", "unrecognized", "2026-12-08 11:00:00.0"))
                .put(photo("older", "capture-old", "F", "2026-12-07 12:00:00.0"));
        JSONArray groups = CloudCameraProtocol.groupPhotos(raw);
        check(groups.length() == 2, "OEM task_id groups remain distinct");
        JSONObject latest = groups.getJSONObject(0);
        JSONArray items = latest.getJSONArray("items");
        check("2026-12-08 11:00:00".equals(latest.getString("time")) && "capture-new".equals(latest.getString("taskId")),
                "group timestamp and real task identifier preserved");
        check(items.length() == 5, "unknown camera directions do not discard returned photos");
        check("F".equals(items.getJSONObject(0).getString("dir")) && "D".equals(items.getJSONObject(1).getString("dir"))
                && "R".equals(items.getJSONObject(2).getString("dir")) && "P".equals(items.getJSONObject(3).getString("dir")),
                "original front-left-rear-right order");
        check("前方".equals(items.getJSONObject(0).getString("directionLabel"))
                && "?".equals(items.getJSONObject(4).getString("dir")), "direction labels stay tied to filename evidence");
        check("front".equals(items.getJSONObject(0).getString("id")), "server media ID retained for later freshness comparison");
        check("capture-old".equals(groups.getJSONObject(1).getString("taskId")), "older photos stay identified as their original task");
        JSONArray fallback = CloudCameraProtocol.groupPhotos(new JSONArray().put(photo("file-only", null, "F", "2026-12-08 11:00:00")));
        check("file-only".equals(fallback.getJSONObject(0).getString("groupId"))
                && fallback.getJSONObject(0).getString("taskId").isEmpty()
                && fallback.getJSONObject(0).getJSONArray("items").getJSONObject(0).getString("taskId").isEmpty(),
                "file ID fallback groups photos without inventing a dispatched task ID");
        check(CloudCameraProtocol.groupPhotos(new JSONArray()).length() == 0, "empty media response remains empty");
        JSONObject missing = new JSONObject().put("id", JSONObject.NULL).put("name", "short-name").put("thumbnail", JSONObject.NULL);
        JSONArray noData = CloudCameraProtocol.groupPhotos(new JSONArray().put(missing));
        JSONObject unknown = noData.getJSONObject(0).getJSONArray("items").getJSONObject(0);
        check(unknown.getString("dir").equals("?") && unknown.getString("thumb").isEmpty(), "missing fields do not become synthetic images or directions");
        check("https://incallapi.changan.com.cn/path/photo.jpg".equals(CloudCameraProtocol.normalizeImageUrl("/path/photo.jpg")),
                "relative URL resolves to OEM base");
        check("https://media.changan.com.cn/image.jpg".equals(CloudCameraProtocol.normalizeImageUrl("//media.changan.com.cn/image.jpg")),
                "protocol-relative image URL is HTTPS");
        for (String invalid : new String[]{"http://media.changan.com.cn/image.jpg", "javascript:alert(1)", "file:///secret",
                "https://user:password@media.changan.com.cn/image.jpg", "https://127.0.0.1/image.jpg",
                "https://localhost/image.jpg", "https://host.local/image.jpg", "https://media.changan.com.cn:8443/image.jpg"})
            check(CloudCameraProtocol.normalizeImageUrl(invalid).isEmpty(), "reject unsupported image URL: " + invalid.split(":")[0]);
    }

    private static void imageTransport() throws Exception {
        final byte[] png = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Y9ZrJkAAAAASUVORK5CYII=");
        AtomicInteger calls = new AtomicInteger();
        CloudCameraProtocol.ImageTransport fake = (address, headers) -> {
            calls.incrementAndGet();
            if (headers.size() != 1 || !headers.containsKey("Accept")) throw new AssertionError("account headers must never reach media hosts");
            return new CloudCameraProtocol.ImageResponse(200, "image/png", png);
        };
        byte[] loaded = CloudCameraProtocol.image("https://images.vendor.com/image.png", new String[]{"synthetic-account-secret"}, fake);
        check(loaded == png && calls.get() == 1, "trusted-list image can load from OEM-selected CDN without account headers");
        rejects(() -> CloudCameraProtocol.image("https://images.vendor.com/image.png?token=synthetic-account-secret",
                new String[]{"synthetic-account-secret"}, fake), "account token in image URL rejected before transport");
        rejects(() -> CloudCameraProtocol.image("https://images.vendor.com/image.png?key=synthetic%2Daccount%2Dsecret",
                new String[]{"synthetic-account-secret"}, fake), "percent-encoded account token cannot escape image guard");
        rejects(() -> CloudCameraProtocol.image("http://images.vendor.com/image.png", new String[0], fake), "cleartext image blocked before transport");
        check(calls.get() == 1, "rejected image URLs never reach transport");
        rejects(() -> CloudCameraProtocol.image("https://images.vendor.com/image.png", new String[0],
                (address, headers) -> new CloudCameraProtocol.ImageResponse(302, "", new byte[0])), "redirect is not followed");
        rejects(() -> CloudCameraProtocol.image("https://images.vendor.com/image.png", new String[0],
                (address, headers) -> new CloudCameraProtocol.ImageResponse(403, "", new byte[0])), "expired media URL is an image failure");
        rejects(() -> CloudCameraProtocol.image("https://images.vendor.com/image.png", new String[0],
                (address, headers) -> new CloudCameraProtocol.ImageResponse(200, "text/html", "<html>login</html>".getBytes("UTF-8"))),
                "HTML response is not displayed as a vehicle photo");
        rejects(() -> CloudCameraProtocol.image("https://images.vendor.com/image.svg", new String[0],
                (address, headers) -> new CloudCameraProtocol.ImageResponse(200, "image/svg+xml", "<svg/>".getBytes("UTF-8"))),
                "untrusted vector markup is not loaded as bitmap content");
        rejects(() -> CloudCameraProtocol.image("https://images.vendor.com/image.png", new String[0],
                (address, headers) -> new CloudCameraProtocol.ImageResponse(200, "image/png", new byte[CloudCameraProtocol.MAX_IMAGE_BYTES + 1])),
                "oversized image rejected");
    }

    public static String run(Context context) throws Exception {
        if (!"cn.eado1027.phone.offlinechecks".equals(context.getPackageName())) throw new AssertionError("isolated camera checks required");
        main(new String[0]);
        CloudVehicleClient client = new CloudVehicleClient(context);
        rejects(() -> client.capture360("bad"), "invalid camera PIN is rejected before network or control guard");
        check(!CloudVehicleClient.isSupportedCommand("photograph"), "camera capture has a dedicated confirmed API rather than arbitrary command admission");
        return checks + " camera protocol checks passed";
    }
}
