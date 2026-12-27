package cn.eado1027.track;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.DhcpInfo;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import java.io.File;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.Objects;

/** One application-scoped listener, owned by either the pairing screen or the running recorder. */
final class ModernHotspotCoordinator implements HotspotCoordinator.Backend {
    private static final String TYPE = "_eado-track._tcp.";
    private static final String REMEMBERED = "remembered-peer";
    private static final long MANUAL_DURATION_MS = 600_000L;
    private static ModernHotspotCoordinator instance;

    static ModernHotspotCoordinator get(Context context) {
        if (instance == null) instance = new ModernHotspotCoordinator(context.getApplicationContext());
        return instance;
    }

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;
    private final ConnectivityManager connectivity;
    private final NsdManager nsd;
    private final Runnable refresh = this::reconcile;
    private Publication publication;
    private boolean advertised;
    private final TrackHotspotServer.Recovery recovery = new TrackHotspotServer.Recovery();
    private final Runnable health = this::reconcile;
    private final Runnable publicationTimeout = () -> {
        if (publication != null && !advertised) {
            Publication stale = publication;
            publication = null;
            unregister(stale);
            scheduleCheck();
        }
    };
    private final Runnable expire = this::stopManual;
    private final ConnectivityManager.NetworkCallback networks = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network network) { networkChanged(); }
        @Override public void onLost(Network network) { networkChanged(); }
        @Override public void onLinkPropertiesChanged(Network network, LinkProperties properties) { networkChanged(); }
    };

    private boolean usingCallbacks, serviceActive, manual, opening;
    private int generation;
    private WifiAddress target;
    private TrackHotspotServer server;
    private String problem = "";

    private ModernHotspotCoordinator(Context context) {
        this.context = context;
        prefs = context.getSharedPreferences("track-hotspot-private", Context.MODE_PRIVATE);
        connectivity = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        nsd = (NsdManager) context.getSystemService(Context.NSD_SERVICE);
    }

    @Override public void serviceActive(boolean active) {
        serviceActive = active;
        reconcile();
    }

    @Override public void startManual() {
        manual = true;
        main.removeCallbacks(expire);
        main.postDelayed(expire, MANUAL_DURATION_MS);
        reconcile();
    }

    @Override public void stopManual() {
        manual = false;
        main.removeCallbacks(expire);
        reconcile();
    }

    @Override public boolean isManual() { return manual; }
    @Override public TrackHotspotServer server() { return server; }
    @Override public boolean isAdvertised() { return advertised; }
    @Override public boolean hasRemembered() { return prefs.contains(REMEMBERED); }
    @Override public String problem() { return problem; }

    @Override public boolean approve(TrackHotspotServer.Pairing visible) {
        if (!manual || server == null || !server.approvePairing(visible)) return false;
        byte[] key = server.rememberedKey();
        if (key == null) return false;
        try {
            prefs.edit().putString(REMEMBERED, Base64.encodeToString(key, Base64.NO_WRAP)).apply();
        } finally {
            Arrays.fill(key, (byte) 0);
        }
        reconcile();
        return true;
    }

    @Override public void forget() {
        prefs.edit().remove(REMEMBERED).apply();
        stopListener();
        reconcile();
    }

    private byte[] remembered() {
        String saved = prefs.getString(REMEMBERED, null);
        if (saved == null) return null;
        try {
            byte[] key = Base64.decode(saved, Base64.NO_WRAP);
            if (key.length == 32) return key;
        } catch (IllegalArgumentException ignored) { }
        prefs.edit().remove(REMEMBERED).apply();
        return null;
    }

    private void networkChanged() {
        main.removeCallbacks(refresh);
        main.postDelayed(refresh, 150L);
    }

    private boolean requested() { return manual || (serviceActive && hasRemembered()); }

    private void scheduleCheck() {
        main.removeCallbacks(health);
        if (opening || (publication != null && !advertised)) return;
        long delay = recovery.next(requested(), server != null && (advertised || nsd == null));
        if (delay >= 0L) main.postDelayed(health, delay);
    }

    private void reconcile() {
        main.removeCallbacks(health);
        boolean needed = requested();
        reconcileCallbacks(needed);
        if (!needed) {
            stopListener();
            recovery.next(false, false);
            return;
        }
        WifiAddress wifi = address();
        if (wifi == null) {
            stopListener();
            problem = "等待车机获取 Wi-Fi 地址，将自动重试";
            scheduleCheck();
            return;
        }
        if (wifi.equals(target) && (server != null || opening)) {
            if (server != null) {
                server.allowPairing(manual && !hasRemembered());
                if (publication == null) register(server, wifi);
                scheduleCheck();
            }
            return;
        }
        stopListener();
        target = wifi;
        problem = "正在开启热点同步…";
        opening = true;
        int request = generation;
        byte[] key = remembered();
        boolean allowPair = manual && key == null;
        File directory = new File(context.getFilesDir(), "trips");
        new Thread(() -> {
            TrackHotspotServer started = null;
            try {
                started = new TrackHotspotServer(directory, wifi.ip, wifi.prefix, TrackHotspotServer.PORT,
                        0L, key, allowPair);
            } catch (IOException | RuntimeException ignored) {
            } finally {
                if (key != null) Arrays.fill(key, (byte) 0);
            }
            TrackHotspotServer ready = started;
            main.post(() -> publish(request, wifi, ready));
        }, "track-hotspot-open").start();
    }

    private void publish(int request, WifiAddress wifi, TrackHotspotServer ready) {
        if (generation != request) {
            if (ready != null) ready.close();
            return;
        }
        opening = false;
        if (ready == null) {
            problem = "同步服务暂未就绪，将自动重试";
            scheduleCheck();
            return;
        }
        server = ready;
        server.allowPairing(manual && !hasRemembered());
        problem = "";
        register(ready, wifi);
        scheduleCheck();
        new Thread(() -> {
            ready.serve();
            main.post(() -> {
                if (server == ready) {
                    stopListener();
                    problem = "同步服务已断开，正在重连";
                    scheduleCheck();
                }
            });
        }, "track-hotspot-transfer").start();
    }

    private void reconcileCallbacks(boolean needed) {
        if (connectivity == null || needed == usingCallbacks) return;
        if (needed) {
            try {
                connectivity.registerNetworkCallback(new NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), networks);
                usingCallbacks = true;
            } catch (RuntimeException ignored) { }
        } else {
            usingCallbacks = false;
            try { connectivity.unregisterNetworkCallback(networks); } catch (RuntimeException ignored) { }
        }
    }

    private void stopListener() {
        main.removeCallbacks(publicationTimeout);
        main.removeCallbacks(health);
        if (server != null || opening || target != null) ++generation;
        TrackHotspotServer old = server;
        server = null;
        opening = false;
        target = null;
        advertised = false;
        Publication registration = publication;
        publication = null;
        unregister(registration);
        if (old != null) old.close();
    }

    private void register(TrackHotspotServer ready, WifiAddress wifi) {
        if (nsd == null) return;
        NsdServiceInfo info = new NsdServiceInfo();
        info.setServiceName("1027EADO-Track");
        info.setServiceType(TYPE);
        info.setPort(ready.port());
        info.setAttribute("proto", "3");
        if (Build.VERSION.SDK_INT >= 33 && wifi.network != null) info.setNetwork(wifi.network);
        Publication registration = new Publication();
        publication = registration;
        try {
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, registration);
            main.postDelayed(publicationTimeout, 8000L);
        } catch (RuntimeException ignored) {
            publication = null;
        }
    }

    private void unregister(Publication registration) {
        if (nsd == null || registration == null) return;
        try { nsd.unregisterService(registration); } catch (RuntimeException ignored) { }
    }

    private final class Publication implements NsdManager.RegistrationListener {
        @Override public void onRegistrationFailed(NsdServiceInfo info, int code) {
            main.post(() -> {
                if (publication == this) {
                    main.removeCallbacks(publicationTimeout);
                    publication = null;
                    advertised = false;
                    scheduleCheck();
                }
            });
        }
        @Override public void onUnregistrationFailed(NsdServiceInfo info, int code) { }
        @Override public void onServiceUnregistered(NsdServiceInfo info) { onRegistrationFailed(info, 0); }
        @Override public void onServiceRegistered(NsdServiceInfo info) {
            main.post(() -> {
                if (publication == this) {
                    main.removeCallbacks(publicationTimeout);
                    advertised = true;
                    scheduleCheck();
                } else unregister(this);
            });
        }
    }

    private static final class WifiAddress {
        final Inet4Address ip;
        final int prefix;
        final Network network;

        WifiAddress(Inet4Address ip, int prefix, Network network) {
            this.ip = ip;
            this.prefix = prefix;
            this.network = network;
        }
        @Override public boolean equals(Object other) {
            if (!(other instanceof WifiAddress)) return false;
            WifiAddress wifi = (WifiAddress) other;
            return ip.equals(wifi.ip) && prefix == wifi.prefix && Objects.equals(network, wifi.network);
        }
        @Override public int hashCode() { return Objects.hash(ip, prefix, network); }
    }

    private WifiAddress address() {
        try {
            if (connectivity != null) {
                for (Network network : connectivity.getAllNetworks()) {
                    NetworkCapabilities caps = connectivity.getNetworkCapabilities(network);
                    if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                            || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
                    LinkProperties properties = connectivity.getLinkProperties(network);
                    if (properties == null) continue;
                    for (LinkAddress link : properties.getLinkAddresses()) {
                        if (usable(link.getAddress())) {
                            return new WifiAddress((Inet4Address) link.getAddress(), link.getPrefixLength(), network);
                        }
                    }
                }
            }
        } catch (RuntimeException ignored) { }
        try {
            // Fallback for older head units whose LinkProperties are unreliable.
            WifiManager wifi = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
            if (wifi == null || !wifi.isWifiEnabled()) return null;
            WifiInfo connected = wifi.getConnectionInfo();
            if (connected == null || connected.getIpAddress() == 0) return null;
            int raw = connected.getIpAddress();
            InetAddress ip = InetAddress.getByAddress(new byte[]{(byte) raw, (byte) (raw >>> 8),
                    (byte) (raw >>> 16), (byte) (raw >>> 24)});
            if (!usable(ip)) return null;
            DhcpInfo dhcp = wifi.getDhcpInfo();
            int mask = dhcp == null ? 0 : Integer.reverseBytes(dhcp.netmask);
            return new WifiAddress((Inet4Address) ip, Integer.numberOfLeadingZeros(~mask), null);
        } catch (IOException | RuntimeException ignored) { return null; }
    }

    private static boolean usable(InetAddress ip) {
        return ip instanceof Inet4Address && ip.isSiteLocalAddress() && !ip.isAnyLocalAddress()
                && !ip.isLoopbackAddress() && !ip.isMulticastAddress();
    }
}
