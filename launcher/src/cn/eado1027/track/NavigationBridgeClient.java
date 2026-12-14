package cn.eado1027.track;

import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.view.MotionEvent;
import android.view.Surface;

/** App-side fixed Binder client. No private key, network server or shell command is exposed. */
public final class NavigationBridgeClient {
    private static volatile IBinder checkedBridge;
    private static volatile int checkedVersion;
    private static volatile long lastLease;
    private static volatile boolean pendingBootstrap;
    public static boolean hasPendingBootstrap() { return pendingBootstrap; }
    public static boolean isAvailable() {
        IBinder current = NavigationBridgeProvider.getBridge();
        if (current == null) return false;
        if (current != checkedBridge) {
            int version = 0;
            Parcel p = data(), r = Parcel.obtain();
            try { transact(NavigationBridgeProtocol.PING, p, r); version = r.readInt(); }
            catch (Exception ignored) { }
            finally { p.recycle(); r.recycle(); }
            // A transient Binder failure must not cache an unavailable version
            // forever for the same live helper. Registration validates v3 too.
            if (version != 0) { checkedVersion = version; checkedBridge = current; }
            else { checkedVersion = 0; checkedBridge = null; }
        }
        return checkedVersion == NavigationBridgeProtocol.VERSION;
    }

    public static final class Attachment {
        public final int displayId;
        public final long lease;
        Attachment(int id, long lease) { this.displayId = id; this.lease = lease; }
    }

    public static void observe(Runnable callback) { NavigationBridgeProvider.observe(callback); }
    public static void unobserve(Runnable callback) { NavigationBridgeProvider.unobserve(callback); }

    private static Parcel data() {
        Parcel p = Parcel.obtain();
        p.writeInterfaceToken(NavigationBridgeProtocol.DESCRIPTOR);
        return p;
    }

    private static void transact(int operation, Parcel data, Parcel reply) throws RemoteException {
        IBinder b = NavigationBridgeProvider.getBridge();
        if (b == null || !b.transact(operation, data, reply, 0)) throw new RemoteException("Navigation helper unavailable");
        reply.readException();
    }

    public static int create(Surface surface, int width, int height, int density, String navigationPackage) throws RemoteException {
        return attach(surface, width, height, density, navigationPackage).displayId;
    }

    public static Attachment attach(Surface surface, int width, int height, int density, String navigationPackage) throws RemoteException {
        Parcel p = data(), r = Parcel.obtain();
        try {
            surface.writeToParcel(p, 0);
            p.writeInt(width); p.writeInt(height); p.writeInt(density); p.writeString(navigationPackage);
            transact(NavigationBridgeProtocol.CREATE, p, r);
            Attachment result = new Attachment(r.readInt(), r.readLong());
            lastLease = result.lease;
            return result;
        } finally { p.recycle(); r.recycle(); }
    }

    public static void start() throws RemoteException {
        start(lastLease);
    }
    public static void start(long lease) throws RemoteException {
        if (!startIfReady(lease)) throw new RemoteException("Navigation MainMapActivity is not ready");
    }
    /** Atomic ready-task lookup/handoff. False never launches a Splash/launcher Activity. */
    public static boolean startIfReady(long lease) throws RemoteException {
        Parcel p = data(), r = Parcel.obtain();
        try {
            p.writeLong(lease); transact(NavigationBridgeProtocol.START, p, r);
            boolean ready = r.readInt() == 1;
            if (ready) pendingBootstrap = false;
            return ready;
        }
        finally { p.recycle(); r.recycle(); }
    }

    public static void resize(int width, int height, int density) throws RemoteException {
        resize(lastLease, width, height, density);
    }
    public static void resize(long lease, int width, int height, int density) throws RemoteException {
        Parcel p = data(), r = Parcel.obtain();
        try {
            p.writeLong(lease); p.writeInt(width); p.writeInt(height); p.writeInt(density);
            transact(NavigationBridgeProtocol.RESIZE, p, r);
        } finally { p.recycle(); r.recycle(); }
    }

    public static boolean input(MotionEvent event) throws RemoteException {
        return input(lastLease, event);
    }
    public static boolean input(long lease, MotionEvent event) throws RemoteException {
        Parcel p = data(), r = Parcel.obtain();
        try {
            p.writeLong(lease); event.writeToParcel(p, 0);
            transact(NavigationBridgeProtocol.INPUT, p, r);
            return r.readInt() == 1;
        } finally { p.recycle(); r.recycle(); }
    }

    public static void release() {
        release(lastLease);
    }
    public static void release(long lease) {
        Parcel p = data(), r = Parcel.obtain();
        try { p.writeLong(lease); transact(NavigationBridgeProtocol.RELEASE, p, r); }
        catch (Exception ignored) { }
        finally { p.recycle(); r.recycle(); }
    }
    public static void detach(long lease) {
        Parcel p = data(), r = Parcel.obtain();
        try { p.writeLong(lease); transact(NavigationBridgeProtocol.DETACH, p, r); }
        catch (Exception ignored) { }
        finally { p.recycle(); r.recycle(); }
    }
    public static boolean bootstrapIfNeeded(long lease) throws RemoteException {
        Parcel p = data(), r = Parcel.obtain();
        try {
            p.writeLong(lease); transact(NavigationBridgeProtocol.BOOTSTRAP, p, r);
            boolean accepted = r.readInt() == 1;
            pendingBootstrap = accepted;
            return accepted;
        }
        finally { p.recycle(); r.recycle(); }
    }
    public static void cancelBootstrap(long lease) {
        cancelBootstrapAndCheckReady(lease);
    }
    /** Cancel without moving any task; report only a MainMap already on this display. */
    public static boolean cancelBootstrapAndCheckReady(long lease) {
        Parcel p = data(), r = Parcel.obtain();
        try { p.writeLong(lease); transact(NavigationBridgeProtocol.CANCEL_BOOTSTRAP, p, r); return r.readInt() == 1; }
        catch (Exception ignored) { return false; }
        finally { pendingBootstrap = false; p.recycle(); r.recycle(); }
    }
    private NavigationBridgeClient() { }
}
