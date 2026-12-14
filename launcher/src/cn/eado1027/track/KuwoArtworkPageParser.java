package cn.eado1027.track;

import java.math.BigDecimal;
import java.net.URI;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/** Reads the verified official Nuxt literal format. Never evaluates JavaScript. */
public final class KuwoArtworkPageParser {
    public static final int MAX_PAGE_BYTES = 1536 * 1024;
    private KuwoArtworkPageParser() { }

    public static final class Result {
        public final boolean success;
        public final String artworkUri, message;
        private Result(String uri, String message) { this.artworkUri = uri; this.message = message; success = !uri.isEmpty(); }
    }

    public static Result parse(String html, String mediaId, String title, String artist) {
        if (html == null || html.length() > MAX_PAGE_BYTES || !validId(mediaId)
                || normalized(title).isEmpty() || normalized(artist).isEmpty()) return failure();
        try {
            int marker = html.indexOf("window.__NUXT__=");
            if (marker < 0) return failure();
            int scriptEnd = html.indexOf("</script", marker);
            if (scriptEnd < 0) return failure();
            String expression = html.substring(marker + "window.__NUXT__=".length(), scriptEnd).trim();
            String prefix = "(function(";
            if (!expression.startsWith(prefix)) return failure();
            int parametersEnd = expression.indexOf(')', prefix.length());
            if (parametersEnd < 0) return failure();
            String[] parameters = expression.substring(prefix.length(), parametersEnd).split(",", -1);
            if (parameters.length > 64) return failure();
            int cursor = space(expression, parametersEnd + 1);
            if (expression.charAt(cursor++) != '{') return failure();
            cursor = space(expression, cursor);
            if (!expression.startsWith("return", cursor)) return failure();
            cursor = space(expression, cursor + 6);
            if (expression.charAt(cursor) != '{') return failure();
            int bodyStart = cursor, bodyEnd = balanced(expression, cursor, '{', '}');
            cursor = space(expression, bodyEnd + 1);
            if (expression.charAt(cursor++) != '}') return failure();
            cursor = space(expression, cursor);
            if (expression.charAt(cursor) != '(') return failure();
            int argumentsEnd = balanced(expression, cursor, '(', ')');
            List<Object> arguments = arguments(expression.substring(cursor + 1, argumentsEnd));
            if (arguments.size() != parameters.length) return failure();
            cursor = space(expression, argumentsEnd + 1);
            if (expression.charAt(cursor++) != ')') return failure();
            cursor = space(expression, cursor);
            if (cursor < expression.length() && expression.charAt(cursor) == ';') cursor = space(expression, cursor + 1);
            if (cursor != expression.length()) return failure();
            Map<String, Object> bindings = new HashMap<String, Object>();
            for (int i = 0; i < parameters.length; i++) {
                String name = parameters[i].trim(); Object value = arguments.get(i);
                if (!identifier(name) || bindings.containsKey(name) || !primitive(value)) return failure();
                bindings.put(name, value);
            }
            String body = expression.substring(bodyStart, bodyEnd + 1);
            int songStart = songObject(body);
            if (songStart < 0) return failure();
            int songEnd = balanced(body, songStart, '{', '}');
            Map<String, String> fields = fields(body, songStart + 1, songEnd);
            Object returnedId = resolve(fields.get("rid"), bindings);
            String rid = returnedId instanceof Number
                    ? new BigDecimal(returnedId.toString()).toBigIntegerExact().toString() : text(returnedId);
            if (!mediaId.equals(rid)) return failure();
            if (fields.containsKey("musicrid") && !("MUSIC_" + mediaId).equals(text(resolve(fields.get("musicrid"), bindings)))) return failure();
            if (!normalized(title).equals(normalized(text(resolve(fields.get("name"), bindings))))
                    || !normalized(artist).equals(normalized(text(resolve(fields.get("artist"), bindings))))) return failure();
            String uri = safeImageUri(text(resolve(fields.get("pic"), bindings)));
            return uri.isEmpty() ? failure() : new Result(uri, "");
        } catch (Exception unsupported) { return failure(); }
    }

    private static Result failure() { return new Result("", "酷我官网尚未提供可核验的封面"); }
    static boolean validId(String value) { return value != null && value.matches("[1-9][0-9]{0,11}"); }
    private static String normalized(String value) {
        return value == null ? "" : Normalizer.normalize(value, Normalizer.Form.NFKC).trim().replaceAll("[\\s\\u00a0\\u3000]+", " ");
    }
    private static String text(Object value) { return value instanceof String ? ((String) value).trim() : ""; }
    private static boolean primitive(Object value) {
        return value == JSONObject.NULL || value instanceof String || value instanceof Number || value instanceof Boolean;
    }
    private static boolean identifier(String value) { return value.matches("[A-Za-z_$][A-Za-z0-9_$]*"); }
    private static int space(String value, int position) {
        while (position < value.length() && Character.isWhitespace(value.charAt(position))) position++;
        return position;
    }
    private static int quoted(String value, int start) {
        char quote = value.charAt(start);
        for (int i = start + 1; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\') i++;
            else if (c == quote) return i;
        }
        throw new IllegalArgumentException("Unclosed string");
    }
    private static int balanced(String value, int start, char open, char close) {
        int depth = 0;
        for (int i = start; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '"' || c == '\'') { i = quoted(value, i); continue; }
            if (c == open && ++depth > 128) throw new IllegalArgumentException("Nested input");
            if (c == close && --depth == 0) return i;
        }
        throw new IllegalArgumentException("Unclosed object");
    }
    /** Locate an actual property token, skipping all quoted content. */
    private static int songObject(String value) {
        int found = -1;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '"' || c == '\'') { i = quoted(value, i); continue; }
            if (!Character.isLetter(c) && c != '_' && c != '$') continue;
            int end = i + 1;
            while (end < value.length() && (Character.isLetterOrDigit(value.charAt(end)) || value.charAt(end) == '_' || value.charAt(end) == '$')) end++;
            if ("songinfo".equals(value.substring(i, end))) {
                int colon = space(value, end), object = space(value, colon + 1);
                if (colon < value.length() && value.charAt(colon) == ':' && object < value.length() && value.charAt(object) == '{') {
                    if (found >= 0) throw new IllegalArgumentException("Ambiguous song");
                    found = object;
                }
            }
            i = end - 1;
        }
        return found;
    }
    private static Map<String, String> fields(String value, int start, int end) throws Exception {
        Map<String, String> result = new HashMap<String, String>(); int count = 0;
        for (int cursor = start; cursor < end;) {
            if (++count > 128) throw new IllegalArgumentException("Too many fields");
            cursor = space(value, cursor); int keyStart = cursor;
            while (cursor < end && value.charAt(cursor) != ':') cursor++;
            String key = value.substring(keyStart, cursor).trim();
            if (key.startsWith("\"")) key = new JSONArray("[" + key + "]").getString(0);
            if (!identifier(key) || cursor >= end || result.containsKey(key)) throw new IllegalArgumentException("Invalid property");
            int valueStart = space(value, cursor + 1), nested = 0;
            cursor = valueStart;
            for (; cursor < end; cursor++) {
                char c = value.charAt(cursor);
                if (c == '"' || c == '\'') { cursor = quoted(value, cursor); continue; }
                if (c == '{' || c == '[' || c == '(') { if (++nested > 128) throw new IllegalArgumentException("Nested property"); }
                else if (c == '}' || c == ']' || c == ')') nested--;
                if (nested < 0) throw new IllegalArgumentException("Invalid property depth");
                if (c == ',' && nested == 0) break;
            }
            if (nested != 0) throw new IllegalArgumentException("Unclosed property");
            result.put(key, value.substring(valueStart, cursor).trim()); cursor++;
        }
        return result;
    }
    private static Object resolve(String token, Map<String, Object> bindings) throws Exception {
        if (token == null) return JSONObject.NULL;
        if (bindings.containsKey(token)) return bindings.get(token);
        return literal(token);
    }
    /** org.json accepts non-JSON syntax too; validate the primitive grammar first. */
    private static List<Object> arguments(String value) throws Exception {
        List<Object> result = new ArrayList<Object>();
        for (int start = 0; start < value.length();) {
            int end = start;
            while (end < value.length()) {
                char c = value.charAt(end);
                if (c == '"') { end = quoted(value, end) + 1; continue; }
                if (c == ',') break;
                end++;
            }
            result.add(literal(value.substring(start, end).trim()));
            if (result.size() > 64 || end == value.length() - 1) throw new IllegalArgumentException("Argument limit");
            start = end + 1;
        }
        return result;
    }
    private static Object literal(String token) throws Exception {
        if (token.startsWith("\"")) {
            if (quoted(token, 0) != token.length() - 1) throw new IllegalArgumentException("Trailing expression");
            for (int i = 1; i < token.length() - 1; i++) {
                char c = token.charAt(i);
                if (c < 32) throw new IllegalArgumentException("String control");
                if (c == '\\') {
                    char escape = token.charAt(++i);
                    if (escape == 'u') {
                        for (int j = 0; j < 4; j++) if (Character.digit(token.charAt(++i), 16) < 0) throw new IllegalArgumentException("Unicode escape");
                    } else if ("\"\\/bfnrt".indexOf(escape) < 0) throw new IllegalArgumentException("String escape");
                }
            }
        } else if (!token.matches("(?:true|false|null|-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?)"))
            throw new IllegalArgumentException("Non-literal value");
        Object parsed = new JSONArray("[" + token + "]").get(0);
        if (!primitive(parsed)) throw new IllegalArgumentException("Non-primitive value");
        return parsed;
    }
    private static String safeImageUri(String value) {
        if (value.length() > 4096) return "";
        try {
            URI uri = new URI(value); String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null
                    || !host.toLowerCase(Locale.US).matches("img[0-9]*\\.kuwo\\.cn")
                    || uri.getRawUserInfo() != null || (uri.getPort() != -1 && uri.getPort() != 443)
                    || uri.getRawFragment() != null || uri.getPath() == null || !uri.getPath().startsWith("/")) return "";
            return value;
        } catch (Exception malformed) { return ""; }
    }
}
