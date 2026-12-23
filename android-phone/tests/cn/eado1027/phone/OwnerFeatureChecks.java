package cn.eado1027.phone;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.*;

public final class OwnerFeatureChecks {
    private static int checks;
    private static void check(boolean value, String why) {
        if (!value) throw new AssertionError(why);
        checks++;
    }
    public static void main(String[] args) throws Exception {
        checks = 0;
        for (String msg : new String[]{"token 已过期","TokenExpired","登录已失效","token过期"})
            check(VehicleOperations.expired(new JSONObject().put("code",1).put("message",msg)),"expiry");
        check(!VehicleOperations.expired(new JSONObject().put("code",2).put("msg","控车码错误")),"PIN is not an expiry");
        check(!VehicleOperations.expired(new JSONObject().put("code",0).put("msg","token过期")),"success");
        check(VehicleOperations.expired(new JSONObject().put("code","401")),"unauthorized");
        JSONObject row = new JSONObject().put("taskID","test").put("carId","a").put("cmd","LockDoor")
                .put("cmdSendTime","2026-11-11 20:49:47.0").put("handleStatus","Completed");
        long sent = java.time.OffsetDateTime.parse("2026-11-11T20:49:47+08:00").toInstant().toEpochMilli();
        JSONArray rows = new JSONArray().put(row);
        check(VehicleOperations.doorReceipt(rows,"test","a","LockDoor",sent)!=null,"same task");
        check(VehicleOperations.doorReceipt(rows,"test","b","LockDoor",sent)==null,"wrong car");
        check(VehicleOperations.doorReceipt(rows,"test","a","UnLockDoor",sent)==null,"opposite command");
        check(VehicleOperations.doorReceipt(rows,"test","a","LockDoor",sent+61000)==null,"stale task");
        check(VehicleOperations.doorReceipt(new JSONArray().put(row).put(row),"test","a","LockDoor",sent)==null,"duplicates");
        for (String key : new String[]{"taskId","cmd","resultDesc","cmdSendTime"}) {
            JSONObject bad = new JSONObject(row.toString()).put(key,key.equals("resultDesc")?"车辆离线":"QueryCarStatus");
            check(VehicleOperations.doorReceipt(new JSONArray().put(bad),"test","a","LockDoor",sent)==null,"conflict "+key);
        }
        JSONObject accepted = new JSONObject().put("data",new JSONObject().put("taskID","t"));
        check("t".equals(VehicleOperations.task(accepted)),"nested ID");
        check("".equals(VehicleOperations.task(accepted.put("taskId","other"))),"conflicting IDs");
        check("".equals(VehicleOperations.task(new JSONObject().put("id","t"))),"no row id");
        JSONObject closed = new JSONObject().put("code",1).put("msg","车辆当前已处于关闭车窗状态。");
        check(VehicleOperations.alreadyClosed(closed,"a","CloseWindow"),"exact closed");
        check(!VehicleOperations.alreadyClosed(closed,"a","CloseDormer"),"roof not inferred");
        check(!VehicleOperations.alreadyClosed(closed.put("msg","拒绝：车辆当前已处于关闭车窗状态"),"a","CloseWindow"),"quoted");
        for (int i=0;i<24;i++) rows.put(new JSONObject().put("tboxCmd","QueryCarStatus").put("handleStatus","Timeout")
                .put("cmdSendTime",String.format(Locale.ROOT,"2026-11-12 %02d:01:20.00",i)));
        rows.put(new JSONObject().put("carId","b").put("cmdSendTime","2026-11-13 08:30:00"));
        for (String key : new String[]{"records","list","data"}) {
            JSONArray nested = VehicleOperations.rows(new JSONObject().put("data",new JSONObject().put(key,rows)));
            List<VehicleOperations> entries = VehicleOperations.recent(nested,"a");
            check(entries.size()==20 && entries.get(0).time.equals("2026-11-12 23:01:20"),"scope/date/limit");
            check(entries.get(0).title.equals("查询车况") && entries.get(0).status.equals("超时"),"labels");
        }
        check(VehicleOperations.terminal(new JSONObject().put("handleStatus","RunFailure")).equals("Failed"),"run failure");
        check(VehicleOperations.terminal(new JSONObject().put("handleStatus","Pending")).isEmpty(),"pending");
        List<FuelLedger.Entry> entries = Arrays.asList(new FuelLedger.Entry(3,"200","6","42",true),
                new FuelLedger.Entry(1,"100","23","145",true), new FuelLedger.Entry(2,"125","2","16",false));
        FuelLedger ledger = new FuelLedger(FuelLedger.read(FuelLedger.encode(entries)));
        check("8.00".equals(ledger.consumption) && "0.58".equals(ledger.cost),"full interval and partial fill");
        check(ledger.yuan.intValueExact()==203 && ledger.liters.intValueExact()==31,"totals");
        check(new FuelLedger(Arrays.asList(entries.get(1),new FuelLedger.Entry(2,"100","2","15",false),entries.get(0))).distance==null,"repeated mileage");
        check(new FuelLedger(Arrays.asList(entries.get(1),new FuelLedger.Entry(2,"129","2","15",true))).distance==null,"short gap");
        try { new FuelLedger.Entry(1,"1","-1","3",true); throw new AssertionError("negative fill"); }
        catch (IllegalArgumentException ok) { checks++; }
        check(!VehicleWatch.allow(12.1,12.2,0,5000000),"low voltage");
        check(!VehicleWatch.allow(12.5,12.2,4000000,5000000),"one per hour");
        check(VehicleWatch.allow(12.2,12.2,1000000,5000000),"at threshold");
        check(Double.isNaN(VehicleWatch.voltage(new JSONObject().put("voltage",0))),"invalid voltage");
        System.out.println(checks+" owner feature checks passed");
    }
}
