package cn.eado1027.phone;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Vehicle media grouping; image GETs never carry account headers. */
final class CloudCameraProtocol {
    static final int MAX_IMAGE_BYTES = 8 * 1024 * 1024;
    static final String MEDIA_PATH = "/appserver/api/file/getMediaFilesByUserIdAndCarId";
    static final String DEVICE_ID = CloudProfile.CAMERA_DEVICE_ID;
    private static final URI BASE = URI.create("https://incallapi.changan.com.cn/");
    private static final String[] DIRECTIONS = {"F", "D", "R", "P"};

    interface ImageTransport {
        ImageResponse get(String address, Map<String, String> headers) throws IOException;
    }
    static final class ImageResponse {
        final int status;
        final String contentType;
        final byte[] body;
        ImageResponse(int status, String contentType, byte[] body) {
            this.status = status;
            this.contentType = contentType == null ? "" : contentType;
            this.body = body;
        }
    }
    private CloudCameraProtocol() {}

    static JSONArray groupPhotos(JSONArray rows) throws IOException {
        LinkedHashMap<String, JSONObject> groups = new LinkedHashMap<>();
        try {
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                String id = first(row, "id", "recordId", "fileId");
                String taskId = first(row, "task_id", "taskId");
                String groupId = !taskId.isEmpty() ? taskId : !id.isEmpty() ? id : "unidentified-row-" + i;
                JSONObject group = groups.get(groupId);
                String time = first(row, "time", "createTime", "createdTime", "shootTime", "uploadTime");
                if (time.endsWith(".0")) time = time.substring(0, time.length() - 2);
                if (group == null) {
                    group = new JSONObject().put("groupId", groupId).put("taskId", taskId)
                            .put("time", time).put("items", new JSONArray());
                    groups.put(groupId, group);
                }
                String name = first(row, "name", "fileName");
                String[] parts = name.split("_");
                String direction = parts.length > 3 ? parts[3].toUpperCase(Locale.ROOT) : "?";
                if (!isDirection(direction)) direction = "?";
                JSONObject item = new JSONObject().put("id", id).put("name", name)
                        .put("taskId", taskId).put("groupId", groupId).put("time", time)
                        .put("dir", direction).put("directionLabel", directionLabel(direction))
                        .put("thumb", normalizeImageUrl(first(row, "thumbnail", "thumb")))
                        .put("url", normalizeImageUrl(first(row, "url", "fileUrl", "downloadUrl", "filePath", "path")));
                group.getJSONArray("items").put(item);
            }
            JSONArray result = new JSONArray();
            for (JSONObject group : groups.values()) {
                JSONArray source = group.getJSONArray("items"), ordered = new JSONArray();
                for (String direction : DIRECTIONS) appendDirection(source, ordered, direction);
                appendDirection(source, ordered, "?"); // Keep unknown directions instead of discarding photos.
                group.put("items", ordered);
                result.put(group);
            }
            return result;
        } catch (JSONException malformed) { throw new IOException("车辆影像列表格式错误"); }
    }

    private static void appendDirection(JSONArray source, JSONArray into, String direction) {
        for (int i = 0; i < source.length(); i++) {
            JSONObject item = source.optJSONObject(i);
            if (item != null && direction.equals(item.optString("dir"))) into.put(item);
        }
    }
    private static boolean isDirection(String value) {
        for (String direction : DIRECTIONS) if (direction.equals(value)) return true;
        return false;
    }
    private static String directionLabel(String value) {
        switch (value) {
            case "F": return "前方";
            case "D": return "左侧";
            case "R": return "后方";
            case "P": return "右侧";
            default: return "车外";
        }
    }

    /** Relative and // image paths have an OEM base; plaintext/local URLs are not loaded. */
    static String normalizeImageUrl(String raw) {
        if (raw == null || raw.trim().isEmpty() || raw.length() > 8192) return "";
        try {
            URI uri = BASE.resolve(new URI(raw.trim()));
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || uri.getUserInfo() != null
                    || uri.getFragment() != null || uri.getPort() != -1 && uri.getPort() != 443) return "";
            host = host.toLowerCase(Locale.ROOT);
            if (!host.contains(".") || host.endsWith(".") || host.matches("[0-9.]+") || host.contains(":")
                    || host.endsWith(".local") || host.endsWith(".localhost") || host.endsWith(".internal")
                    || host.endsWith(".invalid") || host.endsWith(".test") || host.endsWith(".example") || host.endsWith(".lan")) return "";
            return uri.toASCIIString();
        } catch (URISyntaxException | IllegalArgumentException invalid) { return ""; }
    }

    static boolean containsAccountCredential(String address, String... secrets) {
        if (address == null || address.isEmpty()) return false;
        String decoded;
        try { decoded = URLDecoder.decode(address, "UTF-8"); }
        catch (Exception invalid) { return true; }
        for (String secret : secrets) {
            if (secret != null && !secret.isEmpty() && (address.contains(secret) || decoded.contains(secret))) return true;
        }
        return false;
    }

    static byte[] image(String address, String[] secrets) throws IOException {
        return image(address, secrets, new HttpsImages());
    }
    static byte[] image(String address, String[] secrets, ImageTransport transport) throws IOException {
        String normalized = normalizeImageUrl(address);
        if (normalized.isEmpty()) throw new IOException("车辆影像未提供可读取的 HTTPS 图片地址");
        if (containsAccountCredential(normalized, secrets)) throw new IOException("图片链接不能携带账号登录凭据");
        ImageResponse response = transport.get(normalized, Collections.singletonMap("Accept", "image/jpeg,image/png,image/webp,image/gif,image/bmp"));
        if (response == null || response.status < 200 || response.status >= 300)
            throw new IOException("图片暂时无法读取，请刷新影像列表后重试");
        if (response.body == null || response.body.length == 0 || response.body.length > MAX_IMAGE_BYTES)
            throw new IOException("车辆图片为空或超过 8 MB");
        if (response.contentType.toLowerCase(Locale.ROOT).startsWith("text/") || !bitmapBytes(response.body))
            throw new IOException("车辆服务未返回可显示的图片");
        return response.body;
    }

    private static boolean bitmapBytes(byte[] bytes) {
        if (bytes.length < 3) return false;
        if ((bytes[0] & 255) == 255 && (bytes[1] & 255) == 216 && (bytes[2] & 255) == 255) return true;
        if (bytes.length >= 8 && (bytes[0] & 255) == 137 && bytes[1] == 80 && bytes[2] == 78 && bytes[3] == 71
                && bytes[4] == 13 && bytes[5] == 10 && bytes[6] == 26 && bytes[7] == 10) return true;
        if (bytes.length >= 6 && new String(bytes, 0, 6, StandardCharsets.US_ASCII).matches("GIF8[79]a")) return true;
        if (bytes[0] == 'B' && bytes[1] == 'M') return true;
        return bytes.length >= 12 && "RIFF".equals(new String(bytes, 0, 4, StandardCharsets.US_ASCII))
                && "WEBP".equals(new String(bytes, 8, 4, StandardCharsets.US_ASCII));
    }

    private static final class HttpsImages implements ImageTransport {
        @Override public ImageResponse get(String address, Map<String, String> headers) throws IOException {
            CloudProfile.requireEnabled();
            HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(10_000);
            connection.setReadTimeout(20_000);
            connection.setUseCaches(false);
            connection.setRequestMethod("GET");
            for (Map.Entry<String, String> header : headers.entrySet()) connection.setRequestProperty(header.getKey(), header.getValue());
            try {
                int status = connection.getResponseCode();
                if (status < 200 || status >= 300) return new ImageResponse(status, "", new byte[0]);
                if (connection.getContentLengthLong() > MAX_IMAGE_BYTES) throw new IOException("车辆图片超过 8 MB");
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                try (InputStream input = connection.getInputStream()) {
                    byte[] buffer = new byte[8192];
                    for (int count; (count = input.read(buffer)) != -1;) {
                        if (bytes.size() + count > MAX_IMAGE_BYTES) throw new IOException("车辆图片超过 8 MB");
                        bytes.write(buffer, 0, count);
                    }
                }
                return new ImageResponse(status, connection.getContentType(), bytes.toByteArray());
            } catch (SecurityException denied) { throw new IOException("图片读取未获得网络权限"); }
            finally { connection.disconnect(); }
        }
    }

    private static String first(JSONObject object, String... keys) {
        for (String key : keys) {
            Object value = object.opt(key);
            if (!(value instanceof String || value instanceof Number)) continue;
            String text = String.valueOf(value).trim();
            if (!text.isEmpty() && !"null".equalsIgnoreCase(text)) return text;
        }
        return "";
    }
}
