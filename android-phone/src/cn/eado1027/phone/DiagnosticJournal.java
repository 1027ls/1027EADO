package cn.eado1027.phone;

import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;

/** Local journal. Never pass request bodies, headers, raw URLs or exception text to record(). */
final class DiagnosticJournal {
    static final String CONTROL = "控车", STATUS = "车况", ACCOUNT = "登录续期", SYNC = "轨迹同步";
    static final String[] AREAS = {"全部", CONTROL, STATUS, ACCOUNT, SYNC};
    static final int LIMIT = 1000;
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT);
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "diagnostic-writer"); thread.setDaemon(true); return thread;
    });
    private static volatile File file;
    private static boolean missed;
    private static final ThreadLocal<String> trace = new ThreadLocal<>();
    static void init(File dir) { file = new File(dir, "diagnostics-v1.jsonl"); }
    static String newTrace() { return UUID.randomUUID().toString().substring(0,8).toUpperCase(Locale.ROOT); }
    static void begin(String id) { trace.set(id); }
    static void end() { trace.remove(); }

    static String repair(String raw) {
        if (raw == null || raw.length()>2048) return "";
        String s = raw.trim();
        if (s.contains("\\u")) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\\\u([a-fA-F0-9]{4})").matcher(s);
            StringBuffer buf = new StringBuffer();
            while (m.find()) m.appendReplacement(buf, java.util.regex.Matcher.quoteReplacement(
                    Character.toString((char)Integer.parseInt(m.group(1),16))));
            m.appendTail(buf); s = buf.toString();
        }
        for (String name : new String[]{"ISO-8859-1","windows-1252","GBK"}) {
            if (s.isEmpty() || (!"GBK".equals(name) && !s.matches("(?s).*[\\u0080-\\u00ff].*"))) continue;
            if ("GBK".equals(name) && !s.matches("(?s).*[杞鎴鎿鍏璇鐧鏈绌鍦涓鏃鍔澶璁褰鎻闂缃宸鐩].*")) continue;
            try {
                java.nio.charset.Charset cs = java.nio.charset.Charset.forName(name);
                byte[] b = s.getBytes(cs);
                String fixed = new String(b, StandardCharsets.UTF_8);
                if (new String(b,cs).equals(s) && !fixed.contains("\ufffd") && fixed.matches("(?s).*\\p{IsHan}.*"))
                    return fixed;
            } catch (IllegalArgumentException ignored) {}
        }
        return s;
    }
    static String safe(String text) {
        if (text == null || text.length() > 1024) return "";
        String s = repair(text);
        String test = s.replaceAll("(?i)token *(?=已?过期|已?失效|无效)", "凭证")
                .replaceAll("(?i)T-?BOX|PIN码|GPS|APP","服务");
        if (s.isEmpty() || s.getBytes(StandardCharsets.UTF_8).length > 600 ||
            !test.matches("[\\p{IsHan}，。！？、：；（）()「」【】“” \\-!?,.0-9]+") ||
            test.replaceAll("[^0-9]","").length() >= 4 ||
            test.matches(".*(地址|经度|纬度|车牌|手机号|姓名|联系[人电]|身份证|验证码[为是：]|密码[为是：]|控车码[为是：]|位于|位置[为是：]|小区|省.+市|[市区].+[路街道巷]|[路街巷弄村镇县][0-9一二三四五六七八九十]|[0-9]号楼|[0-9]\\.[0-9]).*") ||
            !test.matches(".*\\p{IsHan}.*")) return "";
        return s;
    }
    private static final String[] MESSAGES = {"resultDesc","handleStatusDesc","reason","statusDesc",
            "error_description","handleRemark","remark","errorMsg","errorMessage","message","msg","status_msg","error"};
    static String reason(JSONObject envelope) {
        if (envelope == null) return "";
        boolean hidden = false;
        JSONObject[] sources = {envelope.optJSONObject("data"), envelope};
        for (String key : MESSAGES) for (JSONObject obj : sources) {
            if (obj == null || !(obj.opt(key) instanceof String)) continue;
            String text = repair(obj.optString(key,""));
            if (text.toLowerCase(Locale.ROOT).matches("(成功|失败|操作成功|操作失败|请求成功|请求失败|已受理|提交成功|执行成功|执行失败|指令执行成功|指令执行失败|指令未受理|指令发送失败|执行超时|超时|离线|ok|success|completed|failed|failure|runfailure|timeout|offline|null)[。.!！ ]*")) continue;
            String value = safe(text);
            if (!value.isEmpty()) return value;
            hidden |= !text.isEmpty();
        }
        return hidden ? "返回内容已过滤" : "";
    }
    static String failure(String action, String kind, JSONObject data) {
        String why = reason(data);
        return action + "：" + kind + "，" + (why.isEmpty() ? "引力域未提供具体原因" : why);
    }
    static String outcome(String action, JSONObject data) {
        String state = VehicleOperations.terminal(data);
        if ("Completed".equals(state)) return action + "：执行成功";
        if (!"Failed".equals(state)) return "";
        String raw = data.optString("handleStatus","").trim().toLowerCase(Locale.ROOT);
        return failure(action, raw.equals("offline") ? "车辆离线，未确认执行结果"
                : raw.equals("timeout") || raw.equals("timedout") ? "执行超时" : "执行失败", data);
    }

    private static String endpoint(String path) {
        switch (path.substring(path.lastIndexOf('/') + 1)) {
            case "sendAuthcode": return "申请验证码";
            case "stageOne": return "账号登录";
            case "refresh_token": return "登录续期";
            case "cars": return "车辆列表";
            case "data": return "车况";
            case "getCarLocation": return "定位";
            case "getMediaFilesByUserIdAndCarId": return "照片列表";
            case "getControlActionHistory": return "操作记录";
            case "createPinVerifyCode": return "控车验证";
            case "key": return "控车准备";
            case "execute": return "指令提交";
            case "getControlInfo": return "执行回执";
            case "generate": case "authorize": case "token": return "空调授权";
            case "openAir": case "closeAir": return "空调指令";
            default: return "车辆服务";
        }
    }
    static void response(String path, int http, long started, JSONObject obj) {
        if (file == null) return;
        try {
            String name = endpoint(path);
            String area = name.matches("账号登录|登录续期|申请验证码|空调授权") ? ACCOUNT
                    : name.matches("操作记录|控车验证|控车准备|指令提交|执行回执|空调指令") ? CONTROL : STATUS;
            String title = "引力域 · " + name + " · " + (http > 0 ? "HTTP " + http : "网络异常")
                    + " · " + Math.max(0,(System.nanoTime()-started)/1000000) + " ms";
            String body = obj == null ? "" : project(obj,name,0).toString();
            record(area, http >= 200 && http < 300 ? "返回" : "异常", title, body);
        } catch (Exception ignored) { record(CONTROL,"异常","响应摘要生成失败"); }
    }
    // Explicit projection. Do not copy arbitrary values, even below "data".
    static JSONObject project(JSONObject source, String name, int depth) throws JSONException {
        JSONObject out = new JSONObject();
        if (depth > 3) return out;
        for (String key : new String[]{"code","statusCode","errorCode","resultCode","count"}) {
            String v = source.optString(key,"");
            if (v.matches("-?[0-9]{1,6}")) out.put(key,Integer.parseInt(v));
        }
        if (name.matches("账号登录|登录续期|申请验证码|空调授权|控车验证|控车准备")) return out;
        for (String key : MESSAGES) if (source.opt(key) instanceof String) {
            String v = safe(source.optString(key,""));
            if (!v.isEmpty()) out.put(key,v);
        }
        if (name.matches("操作记录|指令提交|执行回执|空调指令")) {
            String state = source.optString("handleStatus","");
            if (state.matches("(?i)completed|failed|runfailure|running|runing|initialized|pending|offline|timed?out")) out.put("handleStatus",state);
            for (String key : new String[]{"cmd","tboxCmd"}) {
                String cmd = source.optString(key,"");
                if (!VehicleOperations.label(cmd).isEmpty()) out.put(key,cmd);
            }
            String when = source.optString("cmdSendTime","");
            if (when.matches("[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,3})?")) out.put("cmdSendTime",when);
            if (source.has("taskId") || source.has("taskID")) out.put("taskId","[已隐藏]");
        }
        if ("车况".equals(name)) for (String key : new String[]{"speed","vehicleSpeed","remainingFuel","remainedOilMile",
                "engineStatus","batteryVoltage","vehicleTemperature","environmentalTemp","driverDoorLock","passengerDoorLock",
                "leftRearDoorLock","rightRearDoorLock","status","temperature"}) {
            Object v = source.opt(key);
            if (v instanceof Number && Math.abs(((Number)v).doubleValue()) <= 999) out.put(key,v);
        }
        for (String key : new String[]{"data","records","list","air"}) {
            JSONObject nested = source.optJSONObject(key);
            if (nested != null && depth < 3) out.put(key,project(nested,name,depth+1));
            JSONArray rows = source.optJSONArray(key);
            if (rows == null || !"操作记录".equals(name) || depth >= 3) continue;
            JSONArray filtered = new JSONArray();
            for (int i=0; i<Math.min(rows.length(),20); i++)
                if (rows.optJSONObject(i)!=null) filtered.put(project(rows.optJSONObject(i),name,depth+1));
            out.put(key,filtered);
        }
        return out;
    }
    static void record(String area,String state,String title) { record(area,state,title,""); }
    private static void record(String area,String state,String title,String body) {
        File dest = file;
        if (dest == null) return;
        try {
            JSONObject item = new JSONObject().put("time",TIME.format(LocalDateTime.now())).put("area",area)
                    .put("state",state).put("event",title).put("trace",trace.get());
            if (!body.isEmpty()) item.put("body",body.length()>8192 ? body.substring(0,8192)+"…":body);
            byte[] bytes = (item.toString()+"\n").getBytes(StandardCharsets.UTF_8);
            IO.execute(() -> {
                try {
                    if (dest.length()+bytes.length > MAX_BYTES || count < 0 || count >= LIMIT) {
                        List<String> lines = lines(dest);
                        int keep=Math.min(lines.size(),900), length=bytes.length;
                        for (int i=1;i<=keep;i++) {
                            length += lines.get(lines.size()-i).getBytes(StandardCharsets.UTF_8).length+1;
                            if (length > MAX_BYTES * 9 / 10) {keep=i-1; break;}
                        }
                        Path tmp = new File(dest.getParentFile(),dest.getName()+".tmp").toPath();
                        Files.write(tmp,lines.subList(lines.size()-keep,lines.size()),StandardCharsets.UTF_8);
                        Files.move(tmp,dest.toPath(),StandardCopyOption.REPLACE_EXISTING);
                        count=keep;
                    }
                    Files.write(dest.toPath(),bytes,StandardOpenOption.CREATE,StandardOpenOption.APPEND);
                    count++;
                } catch (IOException e) { missed=true; count=-1; }
            });
        } catch (JSONException ignored) {}
    }
    private static int count=-1;
    private static List<String> lines(File dest) throws IOException {
        return dest.exists()?Files.readAllLines(dest.toPath(),StandardCharsets.UTF_8):Collections.emptyList();
    }
    static List<JSONObject> read(String area, boolean clear) throws Exception {
        final File dest=file;
        return IO.submit(() -> {
            List<JSONObject> rows = new ArrayList<>();
            if (clear) { Files.deleteIfExists(dest.toPath()); missed=false; count=0; }
            boolean broken=missed;
            for (String line : lines(dest)) {
                try {
                    JSONObject row = new JSONObject(line);
                    if (AREAS[0].equals(area) || area.equals(row.optString("area"))) rows.add(row);
                } catch (JSONException invalid) { broken=true; }
            }
            if (broken) rows.add(new JSONObject().put("event","部分诊断记录无法保存或读取").put("state","异常"));
            Collections.reverse(rows);
            return rows;
        }).get();
    }
    static String title(JSONObject row) {
        String id=row.optString("trace","");
        return (id.isEmpty()?"":"[#"+id+"] ")+row.optString("event","");
    }
    static String meta(JSONObject row) {
        return row.optString("time","")+"   "+row.optString("area","")+" · "+row.optString("state","");
    }
    static String report(List<JSONObject> rows, String version) {
        StringBuilder out = new StringBuilder("\ufeff1027EADO ").append(version).append("  诊断日志\n");
        for (JSONObject row:rows) {
            out.append('\n').append(meta(row)).append("  ").append(title(row)).append('\n');
            if (row.has("body")) out.append(row.optString("body")).append('\n');
        }
        return out.toString();
    }
}
