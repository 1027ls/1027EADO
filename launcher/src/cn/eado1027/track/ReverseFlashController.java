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
        final boolean ready, busy, signedIn, authorized, enabled, needsClear, servicePaused;
        final String account, message;
        final String[] vehicles;
        final int selected;

        State(JSONObject s, boolean ready, boolean busy, boolean needsClear, String message) {
            this.ready = ready;
            this.busy = busy;
            this.needsClear = needsClear;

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
            authorized = ReverseFlashGate.hasGrant(signedIn, match, signedIn ? s.optString("pin", "") : "");
            enabled = authorized && !s.optBoolean("paused", false);
            servicePaused = authorized && !enabled && s.has("pauseCode");
            this.message = servicePaused && (message == null || message.isEmpty())
                    ? "上次服务拒绝（" + s.optInt("pauseCode") + "），核对后可重新打开开关"
                    : message;
        }

        private State(State prev, String note, boolean working) {
            this(prev, note, working, prev.enabled);
        }

        private State(State prev, String note, boolean working, boolean active) {
            ready = prev.ready;
            busy = working;
            needsClear = prev.needsClear;
            signedIn = prev.signedIn;
            authorized = prev.authorized;
            enabled = active;
            servicePaused = prev.servicePaused;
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
            } catch (ReverseFlashApi.LoginRequired invalid) {
                clear(id, invalid.getMessage());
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
        if (state.signedIn && !state.authorized) run("正在确认绑定车辆", this::loadVehicles);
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

    private static void clearPause(JSONObject s) {
        s.remove("paused");
        s.remove("pauseCode");
    }

    private String loadVehicles(JSONObject s) throws Exception {
        JSONArray cars = readCars(s);
        s.put("cars", cars);
        s.remove("car");
        s.remove("pin");
        clearPause(s);
        vault().write(s.toString());
        return cars.length() == 0 ? "当前账号没有绑定车辆" : "";
    }

    void enable(int index, String pin) {
        State current = state;
        if (!DesktopStartupController.vehicleProfile() || !current.signedIn || current.authorized) return;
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
            clearPause(s);
            vault().write(s.toString());
            return "已开启，首次请求时由车辆服务校验控车码";
        });
    }

    /** Resume only the same authorized vehicle. No command is issued by either setting. */
    synchronized void resume() {
        if (!DesktopStartupController.vehicleProfile() || !state.authorized || state.enabled) return;
        run("正在核对原授权车辆", s -> {
            String choice = s.getString("car");
            JSONArray cars = readCars(s);
            boolean stillBound = false;
            for (int i = 0; i < cars.length(); i++) {
                if (choice.equals(cars.getJSONObject(i).getString("id"))) stillBound = true;
            }
            ReverseSessionPolicy.Binding binding = ReverseSessionPolicy.binding(choice, cars.length(), stillBound);
            if (binding == ReverseSessionPolicy.Binding.INCOMPLETE)
                return "暂未查到绑定车辆，联动保持关闭，已保留授权。请联网后重新打开开关";
            s.put("cars", cars);
            if (binding == ReverseSessionPolicy.Binding.CHANGED) {
                s.remove("car");
                s.remove("pin");
            }
            clearPause(s);
            vault().write(s.toString());
            return stillBound ? "联动已恢复" : "车辆绑定已变化，原授权已清除";
        });
    }

    synchronized void pause() {
        if (!state.enabled) return;
        gate.revoke();
        long id = ++generation;
        state = new State(state, "正在关闭联动", true, false);
        worker.execute(() -> pauseAndKeepGrant(id, "已关闭，重新开启无需重输控车码", null));
    }

    private void pauseAndKeepGrant(long id, String note, Integer serviceCode) {
        if (generation != id) return;
        try {
            JSONObject s = read();
            s.put("paused", true);
            if (serviceCode == null) s.remove("pauseCode");
            else s.put("pauseCode", serviceCode);
            vault().write(s.toString());
            restore(id, note);
        } catch (Exception e) {
            removePin(id, "暂停状态保存失败，已清除授权");
        }
    }

    private void removePin(long id, String note) {
        try {
            JSONObject s = read();
            s.remove("pin");
            clearPause(s);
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
        state = new State(state, logout ? "正在退出登录" : "正在关闭", true, false);
        worker.execute(() -> {
            if (logout) clear(id, "已退出车机登录");
            else removePin(id, "已清除本机闪灯授权");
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

    private String recoverSession(long id, boolean renewed, Network original) {
        if (!ReverseSessionPolicy.mayRenew(renewed, generation == id,
                original != null && original.equals(activeNetwork())))
            return "会话校验未完成，已保留授权，本次未重发";
        try {
            JSONObject s = read();
            if (generation != id) return null;
            ReverseFlashApi.refresh(s, true, null);
            // Persist rotated credentials before the serialized pause/logout task runs.
            vault().write(s.toString());
            return "登录已续期，本次未重发";
        } catch (ReverseFlashApi.LoginRequired invalid) {
            clear(id, invalid.getMessage());
            return null;
        } catch (ReverseFlashApi.Rejected denied) {
            if (denied.accessDenied) {
                pauseAndKeepGrant(id, denied.getMessage() + "，请核对权限", denied.code);
                return null;
            }
        } catch (Exception unavailable) {
            android.util.Log.i("EadoReverse", "会话续期暂未完成");
        }
        return "暂时无法续期，已保留授权，本次未重发";
    }

    /** Only called from Engine for an observed shift. No exported intent, voice or timer trigger. */
    synchronized void onReverse(State grant, Guard guard) {
        if (grant != state || !state.enabled || state.busy || !DesktopStartupController.vehicleProfile()) return;
        final long id = generation;
        if (!guard.valid()) return;
        state = new State(state, "正在请求短闪", true);
        worker.execute(() -> {
            String result;
            ReverseFlashGate.Ticket ticket = null;
            final long startedAt = SystemClock.elapsedRealtime();
            String stage = "guard";
            Network originalNetwork = null;
            boolean renewed = false;
            try {
                if (generation != id) return;
                if (!guard.valid()) throw new ReverseFlashApi.Cancelled();
                int remaining = gate.waitSeconds(SystemClock.elapsedRealtime());
                if (remaining > 0) {
                    android.util.Log.i("EadoReverse", "未发送 reason=cooldown seconds=" + remaining);
                    restore(id, "防止重复闪灯，本次跳过，剩余 " + remaining + " 秒");
                    return;
                }
                stage = "network";
                Network start = activeNetwork();
                originalNetwork = start;
                if (start == null) throw new ReverseFlashApi.Failure("未联网，本次已跳过");
                stage = "gate";
                ticket = gate.begin(SystemClock.elapsedRealtime(), state.enabled,
                        () -> generation == id && start.equals(activeNetwork()) && guard.valid());
                if (ticket == null) throw new ReverseFlashApi.Failure("状态已变或距上次请求不足 "
                        + ReverseFlashGate.COOLDOWN_SECONDS + " 秒，已跳过");
                stage = "local_grant";
                JSONObject s = read();
                if (!new State(s, true, false, false, "").enabled) throw new ReverseFlashApi.Cancelled();
                stage = "refresh";
                renewed = ReverseFlashApi.refresh(s, false, ticket);
                if (renewed) vault().write(s.toString());
                stage = "request";
                ReverseFlashApi.flash(s, ticket);
                android.util.Log.i("EadoReverse", "服务已受理");
                result = "闪灯请求已受理，实际灯光以车辆为准";
            } catch (ReverseFlashApi.LoginRequired invalid) {
                clear(id, invalid.getMessage());
                return;
            } catch (ReverseFlashApi.Expired expired) {
                // Expiry can be reported before the cached TTL. Renew only the account.
                // Never repeat a control operation, even if the request body was not written.
                result = recoverSession(id, renewed, originalNetwork);
                if (result == null) return;
            } catch (ReverseFlashApi.Rejected denied) {
                boolean written = ticket != null && ticket.attempted();
                boolean pause = ReverseSessionPolicy.pauseOnRejection(written, denied.accessDenied);
                android.util.Log.i("EadoReverse", "stage=" + stage + " code=" + denied.code
                        + " attempted=" + written + " pause=" + pause);
                if (pause) {
                    pauseAndKeepGrant(id, denied.getMessage() + "，已暂停联动，请核对授权", denied.code);
                    return;
                }
                result = "闪灯准备未完成（" + denied.code + "），本次跳过，联动仍开启";
            } catch (Exception error) {
                long elapsed = SystemClock.elapsedRealtime() - startedAt;
                String reason = ticket != null && ticket.attempted() ? "uncertain_no_retry"
                        : generation != id ? "revoked"
                        : !guard.valid() ? "shift_cancelled_or_expired"
                        : originalNetwork == null ? "offline"
                        : !originalNetwork.equals(activeNetwork()) ? "network_changed"
                        : error.getClass().getSimpleName();
                android.util.Log.i("EadoReverse", "stage=" + stage + " reason=" + reason + " elapsedMs=" + elapsed);
                result = ticket != null && ticket.attempted() ? "闪灯结果未知，未重发" :
                        error instanceof ReverseFlashApi.Failure ? error.getMessage() : "网络或授权不可用，本次已跳过";
            } finally {
                if (ticket != null) ticket.finish();
            }
            restore(id, result);
        });
    }
}
