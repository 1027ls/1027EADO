package cn.eado1027.phone;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.*;

/** Read-only history. Display labels are never used to identify a command receipt. */
final class VehicleOperations {
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT);
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final String[] ACTIONS = {"cmd", "tboxCmd", "command"};
    private static final String[] IDS = {"taskId", "taskID", "taskid", "task_id"};
    final String title, status, detail, time;
    final long millis;

    private VehicleOperations(JSONObject row) {
        String name = "";
        for (String key : new String[]{"tboxCmd","cmd","command","tboxCmdName","cmdName","actionName","action"}) {
            name = label(text(row, key));
            if (!name.isEmpty()) break;
        }
        if (name.isEmpty()) name = safe(text(row,"tboxCmdName","cmdName","actionName","action"), 32);
        if (name.isEmpty()) {
            String code = text(row,ACTIONS);
            name = code.matches("[a-zA-Z_]{1,32}") ? "远程操作 · " + code : "其他远程操作";
        }
        title = name;
        String raw = text(row,"cmdSendTime","createTime","time","handleTime","operateTime");
        millis = timestamp(raw);
        time = millis < 0 ? "时间未知" : raw.substring(0,19);
        status = status(text(row,"handleStatus","handleStatusDesc","statusDesc","status","result"));
        String info = "Failed".equals(terminal(row)) ? DiagnosticJournal.reason(row)
                : safe(DiagnosticJournal.repair(text(row,"resultDesc","message","msg","remark","handleRemark","handleStatusDesc")),160);
        detail = info.equals(status) ? "" : info;
    }

    static String safe(String value, int limit) {
        return value.length() > limit || value.toLowerCase(Locale.ROOT).matches("(?s).*(token|https?:|password|pin|bearer|\\d{11}).*")
                ? "" : value;
    }

    static String text(JSONObject row, String... keys) {
        if (row != null) for (String key : keys) {
            Object x = row.opt(key);
            if (!(x instanceof String || x instanceof Number)) continue;
            String value = x.toString().trim();
            if (!value.isEmpty() && !"null".equalsIgnoreCase(value)) return value;
        }
        return "";
    }

    private static long timestamp(String raw) {
        if (!raw.matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}(\\.\\d+)?")) return -1;
        try { return LocalDateTime.parse(raw.substring(0,19), CLOCK).atZone(ZONE).toInstant().toEpochMilli(); }
        catch (DateTimeParseException invalid) { return -1; }
    }

    static String label(String command) {
        switch (command.toLowerCase(Locale.ROOT)) {
            case "lockdoor": return "锁车";
            case "unlockdoor": return "解锁";
            case "openwindow": return "开窗";
            case "closewindow": return "关窗";
            case "windowslit": return "车窗留缝";
            case "opendormer": return "开天窗";
            case "closedormer": return "关天窗";
            case "skywindowliftup": return "天窗翘起";
            case "openengine": return "启动发动机";
            case "closeengine": return "关闭发动机";
            case "flashlight": return "闪灯";
            case "remotesearchcar": return "寻车";
            case "openair": case "openaircondition": case "openac": return "开启空调";
            case "closeair": case "closeaircondition": case "closeac": return "关闭空调";
            case "photograph": return "车外拍照";
            case "querycarstatus": case "getcarstatus": case "queryvehiclestatus": case "getvehiclestatus":
            case "querycarstate": case "querycarinfo": case "查询车况": case "车况查询": return "查询车况";
            default: return "";
        }
    }

    private static String status(String raw) {
        switch (raw.toLowerCase(Locale.ROOT)) {
            case "timeout": case "timedout": case "超时": return "超时";
            case "offline": case "离线": return "离线";
            case "1": case "success": case "succeed": case "succeeded": case "completed": case "complete": case "成功": case "完成": return "成功";
            case "0": case "fail": case "failed": case "failure": case "runfailure": case "error": case "失败": return "失败";
            case "2": case "initialized": case "pending": case "processing": case "runing": case "running": case "执行中": return "执行中";
            default: return "未知";
        }
    }

    static JSONArray rows(JSONObject envelope) throws IOException {
        JSONArray values = envelope.optJSONArray("data");
        if (values != null) return values;
        JSONObject data = envelope.optJSONObject("data");
        if (data != null) for (String key : new String[]{"data","list","records"}) {
            values = data.optJSONArray(key);
            if (values != null) return values;
        }
        throw new IOException("操作记录格式异常，请稍后刷新");
    }

    static List<VehicleOperations> recent(JSONArray rows, String car) {
        List<VehicleOperations> entries = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row != null && (!row.has("carId") || car.equals(text(row,"carId")))) entries.add(new VehicleOperations(row));
        }
        entries.sort((a,b) -> Long.compare(b.millis,a.millis));
        return new ArrayList<>(entries.subList(0, Math.min(entries.size(),20)));
    }

    static boolean expired(JSONObject result) {
        String code = text(result,"code");
        if ("0".equals(code)) return false;
        if ("401".equals(code)) return true;
        boolean blank = true;
        for (String key : new String[]{"msg","message"}) {
            String msg = text(result,key).toLowerCase(Locale.ROOT).replaceAll("\\s+","");
            if (!msg.isEmpty()) blank = false;
            if (msg.matches("token(已?过期|已?失效|expired)|登录已(过期|失效)")) return true;
        }
        return blank && "2".equals(code);
    }

    static String task(JSONObject envelope) {
        String id = "";
        for (JSONObject obj : new JSONObject[]{envelope,envelope.optJSONObject("data")}) {
            if (obj == null) continue;
            for (String key : IDS) if (obj.has(key)) {
                String value = text(obj,key);
                if (value.isEmpty() || value.equals("0") || value.equals("-1") || value.length()>256
                        || !id.isEmpty() && !value.equals(id)) return "";
                id = value;
            }
        }
        return id;
    }

    static boolean matches(JSONObject obj, String id, String car, String cmd) {
        if (obj == null || id.isEmpty()) return false;
        Iterator<String> keys = obj.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (("taskId".equalsIgnoreCase(key) || "task_id".equalsIgnoreCase(key)) && !id.equals(text(obj,key))) return false;
            if ("carId".equalsIgnoreCase(key) && !car.equals(text(obj,key))) return false;
        }
        for (String key : ACTIONS) {
            if (!isDoor(cmd) && !key.equals("cmd") && !key.equals("tboxCmd")) continue;
            if (obj.has(key) && !cmd.equalsIgnoreCase(text(obj,key))) return false;
        }
        return true;
    }

    static boolean isDoor(String cmd) { return "LockDoor".equals(cmd) || "UnLockDoor".equals(cmd); }

    static String terminal(JSONObject data) {
        String status = text(data,"handleStatus").toLowerCase(Locale.ROOT);
        if (status.matches("failed|runfailure|offline|timeout|timedout")) return "Failed";
        if (!"completed".equals(status)) return "";
        for (String key : new String[]{"resultDesc","handleStatusDesc","status"})
            if (text(data,key).toLowerCase(Locale.ROOT).matches("(?s).*(失败|超时|未成功|未完成|离线|failed|timeout|offline).*")) return "";
        return "Completed";
    }

    static JSONObject doorReceipt(JSONArray rows, String id, String car, String cmd, long sent) {
        if (!isDoor(cmd) || id.isEmpty() || sent <= 0) return null;
        JSONObject match = null;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            boolean found = false;
            for (String key : IDS) if (id.equals(text(row,key))) found = true;
            if (!found) continue;
            if (match != null || !matches(row,id,car,cmd) || text(row,"cmd","tboxCmd").isEmpty()) return null;
            long time = timestamp(text(row,"cmdSendTime"));
            if (time < 0 || Math.abs(time - sent) > 60_000 || terminal(row).isEmpty()) return null;
            match = row;
        }
        return match;
    }
    static boolean alreadyClosed(JSONObject result, String car, String cmd) {
        String code = text(result,"code");
        JSONObject data = result.optJSONObject("data");
        return code.matches("-?[0-9]+") && !"0".equals(code) && !expired(result)
                && matches(result, "no-task", car, cmd) && (data == null || matches(data,"no-task",car,cmd))
                && closedMessage(text(result,"msg"),cmd)
                && (text(result,"message").isEmpty() || closedMessage(text(result,"message"),cmd));
    }

    private static boolean closedMessage(String msg, String cmd) {
        String part = "CloseWindow".equals(cmd) ? "车窗" : "CloseDormer".equals(cmd) ? "天窗" : "";
        return !part.isEmpty() && msg.matches("车辆当前已处于关闭" + part + "状态[。.]?");
    }

    static boolean closedReceipt(JSONObject data, String cmd) {
        if (!text(data,"handleStatus").toLowerCase(Locale.ROOT).matches("failed|runfailure")) return false;
        String a = text(data,"handleStatusDesc"), b = text(data,"resultDesc");
        return (!a.isEmpty() || !b.isEmpty()) && (a.isEmpty() || closedMessage(a,cmd)) && (b.isEmpty() || closedMessage(b,cmd));
    }
}
