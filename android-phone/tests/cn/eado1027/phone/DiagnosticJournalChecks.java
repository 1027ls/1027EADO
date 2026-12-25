package cn.eado1027.phone;

import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

public final class DiagnosticJournalChecks {
    private static int checks;
    private static void check(boolean value) {
        if (!value) throw new AssertionError("diagnostics case "+(checks+1));
        checks++;
    }
    public static void main(String[] args) throws Exception {
        String reason="请先关闭车门、引擎盖、后备箱、车锁，使车辆处于可远控状态";
        JSONObject denied=new JSONObject().put("handleStatus","RunFailure").put("handleStatusDesc","执行失败")
                .put("resultDesc",reason).put("cmdSendTime","2026-12-25 09:52:40.0").put("tboxCmd","openAir");
        long sent=CloudAirProtocol.recordTime("2026-12-25 09:52:40")+667;
        JSONArray history=new JSONArray().put(denied);
        check(CloudAirProtocol.matchReceipt(history,true,"test","",sent,sent+300)==denied);
        check(CloudAirProtocol.matchReceipt(history,true,"test","task",sent,sent+300)==denied);
        check(CloudAirProtocol.matchReceipt(history,true,"test","",sent+18000,sent+18300)==null);
        check(CloudAirProtocol.matchReceipt(history,false,"test","",sent,sent+300)==null);
        JSONObject second=new JSONObject(denied.toString()).put("handleStatus","Running");
        check(CloudAirProtocol.matchReceipt(new JSONArray().put(denied).put(second),true,"test","",sent,sent+300)==null);
        second.put("taskID","other");
        check(CloudAirProtocol.matchReceipt(new JSONArray().put(second),true,"test","task",sent,sent+300)==null);
        check(CloudAirProtocol.matchReceipt(new JSONArray().put(second),true,"test","other",sent,sent+300)==second);
        check(!CloudAirProtocol.validWindow(new JSONObject().put("taskId","A").put("data",new JSONObject().put("taskID","B"))));
        check(CloudVehicleClient.airHistoryData(new JSONObject().put("code",0).put("data",history)).length()==1);
        check(DiagnosticJournal.repair("è½¦").equals("车"));
        check(DiagnosticJournal.repair("杞﹁締绂荤嚎").equals("车辆离线"));
        check(DiagnosticJournal.repair("\\u8f66\\u95e8").equals("车门"));
        check(DiagnosticJournal.reason(new JSONObject().put("msg","失败").put("data",denied)).equals(reason));
        for (String command:CloudVehicleClient.commands())
            check(DiagnosticJournal.outcome(VehicleOperations.label(command),denied).endsWith(reason));
        check(DiagnosticJournal.outcome("拍照",second).isEmpty());
        check(DiagnosticJournal.outcome("关窗",new JSONObject().put("handleStatus","Timeout").put("reason","唤醒失败")).contains("执行超时，唤醒失败"));
        check(DiagnosticJournal.outcome("关窗",new JSONObject().put("handleStatus","Offline")).contains("未确认"));
        Path dir=Files.createTempDirectory("journal-check");
        try {
            DiagnosticJournal.init(dir.toFile());
            String popup=DiagnosticJournal.outcome("开启空调",denied);
            denied.put("carId","EXCLUDE").put("token","EXCLUDE").put("taskId","EXCLUDE").put("errorMsg","手机号13800000000");
            DiagnosticJournal.begin(DiagnosticJournal.newTrace());
            DiagnosticJournal.response("/getControlActionHistory",200,System.nanoTime(),new JSONObject().put("data",history));
            DiagnosticJournal.record(DiagnosticJournal.CONTROL,"失败",popup);
            DiagnosticJournal.end();
            DiagnosticJournal.response("/stageOne",200,System.nanoTime(),new JSONObject().put("data","EXCLUDE").put("msg","登录敏感信息"));
            List<JSONObject> selected=DiagnosticJournal.read("控车",false);
            check(selected.size()==2 && popup.equals(selected.get(0).optString("event")));
            check(!selected.get(0).optString("trace").isEmpty() && selected.get(0).optString("trace").equals(selected.get(1).optString("trace")));
            String report=DiagnosticJournal.report(DiagnosticJournal.read("全部",false),"test");
            check(report.startsWith("\ufeff") && report.contains(popup) && report.contains("RunFailure"));
            check(!report.contains("EXCLUDE") && !report.contains("13800000000") && !report.contains("登录敏感信息"));
            for(int i=0;i<1020;i++) DiagnosticJournal.record("车况","成功","读取车况");
            check(DiagnosticJournal.read("全部",false).size()<=1000);
            check(DiagnosticJournal.read("全部",true).isEmpty());
        }finally {
            Files.deleteIfExists(dir.resolve("diagnostics-v1.jsonl")); Files.deleteIfExists(dir);
        }
        System.out.println(checks+" diagnostic checks passed");
    }
}
