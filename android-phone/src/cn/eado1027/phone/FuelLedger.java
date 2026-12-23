package cn.eado1027.phone;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class FuelLedger {
    static final class Entry {
        final long time;
        final BigDecimal km, liters, yuan;
        final boolean full;

        Entry(long time, String km, String liters, String yuan, boolean full) {
            if (time <= 0) throw new IllegalArgumentException("日期无效");
            this.time = time;
            this.km = number(km,1,"里程");
            this.liters = number(liters,3,"升数");
            this.yuan = number(yuan,2,"费用");
            if (this.liters.signum() <= 0 || this.yuan.signum() <= 0) throw new IllegalArgumentException("升数和费用须大于 0");
            this.full = full;
        }

        private static BigDecimal number(String raw, int precision, String field) {
            String value = raw.trim();
            if (!value.matches("[0-9]{1,8}([.][0-9]{1," + precision + "})?"))
                throw new IllegalArgumentException(field + "请填非负数字，最多 " + precision + " 位小数");
            return new BigDecimal(value);
        }

        String unitPrice() { return ratio(yuan,liters); }
    }

    static String ratio(BigDecimal amount, BigDecimal base) {
        return amount.divide(base,2,RoundingMode.HALF_UP).toPlainString();
    }

    static String encode(List<Entry> list) throws JSONException {
        JSONArray rows = new JSONArray();
        for (Entry e : list) rows.put(new JSONObject().put("time",e.time).put("km",e.km.toPlainString())
                .put("liters",e.liters.toPlainString()).put("yuan",e.yuan.toPlainString()).put("full",e.full));
        return rows.toString();
    }

    static List<Entry> read(String stored) throws JSONException {
        JSONArray rows = new JSONArray(stored);
        List<Entry> list = new ArrayList<>();
        for (int i=0;i<rows.length();i++) {
            JSONObject e = rows.getJSONObject(i);
            list.add(new Entry(e.getLong("time"),e.getString("km"),e.getString("liters"),e.getString("yuan"),e.getBoolean("full")));
        }
        list.sort((a,b) -> a.time == b.time ? a.km.compareTo(b.km) : Long.compare(a.time,b.time));
        return list;
    }

    BigDecimal liters = BigDecimal.ZERO, yuan = BigDecimal.ZERO, distance;
    String consumption, cost;
    long start, end;

    FuelLedger(List<Entry> ordered) {
        Entry anchor = null, previous = null;
        BigDecimal volume = BigDecimal.ZERO, price = BigDecimal.ZERO;
        boolean increasing = true;
        for (Entry entry : ordered) {
            liters = liters.add(entry.liters);
            yuan = yuan.add(entry.yuan);
            if (anchor != null) {
                increasing &= entry.km.compareTo(previous.km) > 0;
                volume = volume.add(entry.liters);
                price = price.add(entry.yuan);
                BigDecimal delta = entry.km.subtract(anchor.km);
                if (entry.full && increasing && delta.compareTo(BigDecimal.valueOf(30)) >= 0) {
                    start = anchor.time; end = entry.time; distance = delta;
                    consumption = ratio(volume.multiply(BigDecimal.valueOf(100)),delta);
                    cost = ratio(price,delta);
                }
            }
            if (entry.full) { anchor = entry; volume = price = BigDecimal.ZERO; increasing = true; }
            previous = entry;
        }
    }
}
