package cn.eado1027.track;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.SystemClock;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** All account I/O is serialized. The UI receives only masked, non-secret snapshots. */
final class ReverseFlashController {
    interface Guard extends ReverseFlashGate.Condition {}
    private interface Work { String run(JSONObject session) throws Exception; }

    static final class State {
        final boolean ready, busy, signedIn, enabled, needsClear;
        final String account, message;
        final String[] vehicles;
        final int selected;

        State(JSONObject s, boolean ready, boolean busy, boolean needsClear, String message) {
            this.ready = ready;
            this.busy = busy;
            this.needsClear = needsClear;
            this.message = message;
            signedIn = s != null && !s.optString("token", "").isEmpty();
            account = signedIn ? s.optString("account", "") : "";
            JSONArray cars = signedIn ? s.optJSONArray("cars") : null;
            vehicles = new String[cars == null ? 0 : cars.length()];
            int match = -1;
            for (int i = 0; i < vehicles.length; i++) {
                JSONObject car = cars.optJSONObject(i);
                if (car == null) throw new IllegalArgumentException();
                vehicles[i] = car.optString("label", "");
                if (!s.optString("car", "").isEmpty() && s.optString("car").equals(car.optString("id")))
                    match = i;
            }
            selected = match < 0 && vehicles.length == 1 ? 0 : match;
            enabled = match >= 0 && s.optString("pin", "").matches("[0-9]{4,12}");
        }

        private State(State prev, String note, boolean working) {
            ready = prev.ready;
            busy = working;
            needsClear = prev.needsClear;
            signedIn = prev.signedIn;
            enabled = prev.enabled;
            account = prev.account;
            vehicles = prev.vehicles;
            selected = prev.selected;
            message = note;
        }
    }

    private static ReverseFlashController instance;
    static synchronized ReverseFlashController get(Context context) {
        if (instance == null) instance = new ReverseFlashController(context.getApplicationContext());
        return instance;
    }

    private final Context app;
    private final ReverseFlashGate gate = new ReverseFlashGate();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private HeadUnitSessionVault vault;
    private volatile State state = new State(null, false, true, false, "正在读取本机登录状态");
    private volatile long resendAt;
    private volatile long generation;

    private ReverseFlashController(Context context) {
        app = context;
        if (!ReverseFlashProfile.ENABLED) {
            state = new State(null, false, false, false, "此版本未配置授权的车辆服务");
            return;
        }
        worker.execute(() -> restore(0, ""));
    }

    State state() { return state; }

    int smsSeconds() {
        return (int) Math.max(0L, (resendAt - SystemClock.elapsedRealtime() + 999L) / 1000L);
    }

    private HeadUnitSessionVault vault() {
        if (vault == null) vault = new HeadUnitSessionVault(app);
        return vault;
    }

    private JSONObject read() throws Exception {
        String value = vault().read();
        return value == null ? new JSONObject() : new JSONObject(value);
    }

    private synchronized void publish(long id, State next) {
        if (id == generation) state = next;
    }

    private void restore(long id, String note) {
        try {
            publish(id, new State(read(), true, false, false, note));
        } catch (Exception badStore) {
            failedStorage(id);
        }
    }

    private void failedStorage(long id) {
        publish(id, new State(null, true, false, true, "安全存储不可用，请清除本机登录信息"));
    }

    private synchronized void run(String label, Work work) {
        if (!state.ready || state.busy || state.needsClear) return;
        long id = ++generation;
        gate.revoke();
        state = new State(state, label, true);
        worker.execute(() -> {
            if (id != generation) return;
            try {
                String message = work.run(read());
                restore(id, message);
            } catch (ReverseFlashApi.Expired expired) {
                clear(id, expired.getMessage());
            } catch (ReverseFlashApi.Failure e) {
                restore(id, e.getMessage());
            } catch (Exception e) {
                restore(id, "操作未完成，请检查网络、车机时间和安全存储");
            }
        });
    }

    void sendCode(String phone) {
        if (state.signedIn || smsSeconds() > 0) return;
        run("正在发送验证码", s -> {
            if (!phone.matches("1[0-9]{10}")) return "请输入 11 位手机号";
            if (smsSeconds() > 0) return "请稍后再试";
            resendAt = SystemClock.elapsedRealtime() + 60_000L;
            ReverseFlashApi.sendSms(phone);
            return "验证码已发送";
        });
    }

    void login(String phone, String sms) {
        if (state.signedIn) return;
        run("正在登录", ignored -> {
            if (!phone.matches("1[0-9]{10}") || !sms.matches("[0-9]{4,8}")) return "请检查手机号和验证码";
            JSONObject s = ReverseFlashApi.login(phone, sms);
            vault().write(s.toString());
            return loadVehicles(s);
        });
    }

    void reloadCars() {
        if (state.signedIn && !state.enabled) run("正在确认绑定车辆", this::loadVehicles);
    }

    private JSONArray readCars(JSONObject s) throws Exception {
        boolean refreshed = ReverseFlashApi.refresh(s, false, null);
        if (refreshed) vault().write(s.toString());
        try {
            return ReverseFlashApi.cars(s);
        } catch (ReverseFlashApi.Expired expired) {
            if (refreshed) throw expired;
            ReverseFlashApi.refresh(s, true, null);
            vault().write(s.toString());
            return ReverseFlashApi.cars(s);
        }
    }

    private String loadVehicles(JSONObject s) throws Exception {
        JSONArray cars = readCars(s);
        s.put("cars", cars);
        s.remove("car");
        s.remove("pin");
        vault().write(s.toString());
        return cars.length() == 0 ? "当前账号没有绑定车辆" : "";
    }

    void enable(int index, String pin) {
        State current = state;
        if (!current.signedIn || current.enabled) return;
        run("正在核对车辆", s -> {
            if (index < 0 || index >= current.vehicles.length) return "请先确认绑定车辆";
            if (!pin.matches("[0-9]{4,12}")) return "请输入 4 至 12 位数字控车 PIN";
            String choice = s.getJSONArray("cars").getJSONObject(index).getString("id");
            JSONArray cars = readCars(s);
            boolean matched = false;
            for (int i = 0; i < cars.length(); i++) {
                if (choice.equals(cars.getJSONObject(i).getString("id"))) matched = true;
            }
            s.put("cars", cars);
            if (!matched || choice.isEmpty()) {
                s.remove("pin");
                s.remove("car");
                vault().write(s.toString());
                return "车辆绑定已变化，请重新确认";
            }
            s.put("car", choice).put("pin", pin);
            vault().write(s.toString());
            return "已开启，首次请求时由车辆服务校验 PIN";
        });
    }

    private void removePin(long id, String note) {
        try {
            JSONObject s = read();
            s.remove("pin");
            vault().write(s.toString());
            restore(id, note);
        } catch (Exception e) {
            clear(id, "无法单独清除 PIN，已退出登录");
        }
    }

    void disable() { revoke(false); }
    void logout() { revoke(true); }

    private synchronized void revoke(boolean logout) {
        gate.revoke();
        long id = ++generation;
        state = new State(state, logout ? "正在退出登录" : "正在关闭", true);
        worker.execute(() -> {
            if (logout) clear(id, "已退出车机登录");
            else removePin(id, "已关闭并清除控车 PIN");
        });
    }

    private void clear(long id, String message) {
        try {
            vault().clear();
            publish(id, new State(null, true, false, false, message));
        } catch (Exception e) { failedStorage(id); }
    }

    private Network activeNetwork() {
        try {
            ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            NetworkCapabilities caps = n == null ? null : cm.getNetworkCapabilities(n);
            if (caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return n;
        } catch (RuntimeException ignored) { }
        return null;
    }

    int flashSeconds() { return gate.waitSeconds(SystemClock.elapsedRealtime()); }

    /** A single confirmation from the foreground phone UI. No gear event and no saved PIN. */
    synchronized void testFlash(State expected, int index, String pin, Guard foreground) {
        if (!ReverseFlashProfile.ENABLED || expected != state || !state.ready || state.needsClear
                || state.busy || foreground == null || !foreground.valid()
                || !ReverseFlashGate.permitsManual(DesktopStartupController.vehicleProfile(),
                        state.signedIn, state.enabled, index, state.vehicles.length, pin)) return;
        if (flashSeconds() > 0) {
            state = new State(state, "刚刚已发过闪灯请求，请稍后再试", false);
            return;
        }
        final long confirmed = SystemClock.elapsedRealtime();
        final long owner = generation + 1;
        run("正在核对车辆并请求闪灯…", s -> {
            Network network = activeNetwork();
            if (network == null) return "未联网，未发送闪灯请求";
            ReverseFlashGate.Ticket ticket = gate.begin(SystemClock.elapsedRealtime(), true,
                    () -> generation == owner && foreground.valid()
                            && network.equals(activeNetwork())
                            && SystemClock.elapsedRealtime() - confirmed < 12_000L);
            if (ticket == null) return "本次确认已失效，未发送闪灯请求";
            try {
                JSONObject selected = s.getJSONArray("cars").getJSONObject(index);
                String car = selected.getString("id");
                if (car.isEmpty() || !expected.account.equals(s.getString("account"))
                        || !expected.vehicles[index].equals(selected.getString("label")))
                    return "账号或车辆已变化，请重新确认";
                JSONArray verified = readCars(s);
                boolean matches = false;
                for (int i = 0; i < verified.length(); i++) {
                    JSONObject item = verified.getJSONObject(i);
                    if (car.equals(item.getString("id"))
                            && expected.vehicles[index].equals(item.getString("label"))) matches = true;
                }
                if (!matches) {
                    s.put("cars", verified);
                    s.remove("car");
                    s.remove("pin");
                    vault().write(s.toString());
                    return "绑定车辆已变化，未发送闪灯请求";
                }
                // Never put the one-use PIN into the persisted session, including on token refresh.
                JSONObject request = new JSONObject().put("token", s.getString("token"))
                        .put("car", car).put("pin", pin);
                try {
                    ReverseFlashApi.flash(request, ticket);
                    return "长安已受理，请观察实车是否闪灯";
                } finally {
                    request.remove("pin");
                }
            } catch (ReverseFlashApi.Expired | ReverseFlashApi.Rejected known) {
                throw known;
            } catch (Exception failure) {
                if (ticket.attempted()) return "发送结果未知，未重发，请查看实车";
                if (failure instanceof ReverseFlashApi.Failure) throw failure;
                return "核对车辆或连接失败，未发送闪灯请求";
            } finally {
                ticket.finish();
            }
        });
    }

    /** Only called from Engine for an observed shift. No exported intent, voice or timer trigger. */
    synchronized void onReverse(Guard guard) {
        if (!state.enabled || state.busy || !DesktopStartupController.vehicleProfile()) return;
        final long id = generation;
        if (!guard.valid()) return;
        state = new State(state, "正在确认倒挡闪灯", true);
        worker.execute(() -> {
            String result;
            ReverseFlashGate.Ticket ticket = null;
            try {
                if (generation != id) return;
                if (!guard.valid()) throw new ReverseFlashApi.Cancelled();
                Network start = activeNetwork();
                if (start == null) throw new ReverseFlashApi.Failure("未联网，本次已跳过");
                ticket = gate.begin(SystemClock.elapsedRealtime(), state.enabled,
                        () -> generation == id && start.equals(activeNetwork()) && guard.valid());
                if (ticket == null) throw new ReverseFlashApi.Failure("状态已变或距上次闪灯不足 30 秒，已跳过");
                JSONObject s = read();
                if (!new State(s, true, false, false, "").enabled) throw new ReverseFlashApi.Cancelled();
                if (ReverseFlashApi.refresh(s, false, ticket)) vault().write(s.toString());
                ReverseFlashApi.flash(s, ticket);
                result = "闪灯请求已受理，实际灯光以车辆为准";
            } catch (ReverseFlashApi.Expired expired) {
                clear(id, expired.getMessage());
                return;
            } catch (ReverseFlashApi.Rejected denied) {
                removePin(id, denied.getMessage() + "，已暂停联动，请核对授权");
                return;
            } catch (Exception error) {
                result = ticket != null && ticket.attempted() ? "闪灯结果未知，未重发" :
                        error instanceof ReverseFlashApi.Failure ? error.getMessage() : "网络或授权不可用，本次已跳过";
            } finally {
                if (ticket != null) ticket.finish();
            }
            restore(id, result);
        });
    }
}
