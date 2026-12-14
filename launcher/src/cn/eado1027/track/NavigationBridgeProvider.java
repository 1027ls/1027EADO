package cn.eado1027.track;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.os.Parcel;
import android.os.RemoteException;

/** Registered with android.permission.DUMP; shell UID and owner UID are checked again here. */
public final class NavigationBridgeProvider extends ContentProvider {
    private static volatile IBinder bridge;
    private static volatile Runnable observer;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    static IBinder getBridge() {
        IBinder current = bridge;
        return current != null && current.isBinderAlive() ? current : null;
    }

    static void observe(Runnable value) { observer = value; }
    static void unobserve(Runnable value) { if (observer == value) observer = null; }

    private static void changed() {
        Runnable current = observer;
        if (current != null) MAIN.post(current);
    }

    @Override public boolean onCreate() { return true; }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        int caller = Binder.getCallingUid();
        if ("register".equals(method)) {
            if (caller != 2000) throw new SecurityException("Only the Android shell can register");
            if (Build.VERSION.SDK_INT < 26 || extras == null) throw new IllegalArgumentException("Unsupported device");
            final IBinder next = extras.getBinder("bridge");
            if (next == null || !next.isBinderAlive()) throw new IllegalArgumentException("Missing live bridge");
            Parcel probe = Parcel.obtain(), reply = Parcel.obtain();
            try {
                probe.writeInterfaceToken(NavigationBridgeProtocol.DESCRIPTOR);
                if (!next.transact(NavigationBridgeProtocol.PING, probe, reply, 0))
                    throw new IllegalArgumentException("Restart the navigation helper after updating");
                reply.readException();
                if (reply.readInt() != NavigationBridgeProtocol.VERSION)
                    throw new IllegalArgumentException("Navigation helper version does not match");
                next.linkToDeath(new IBinder.DeathRecipient() {
                    @Override public void binderDied() {
                        if (bridge == next) { bridge = null; changed(); }
                    }
                }, 0);
            } catch (RemoteException e) { throw new IllegalStateException("Bridge already stopped", e); }
            finally { probe.recycle(); reply.recycle(); }
            bridge = next;
            changed();
        } else if (!"status".equals(method)) {
            throw new IllegalArgumentException("Unknown operation");
        }
        if (caller != 2000 && caller != Process.myUid()) throw new SecurityException("Owner only");
        Bundle result = new Bundle();
        result.putBoolean("ready", getBridge() != null);
        result.putInt("protocol", NavigationBridgeProtocol.VERSION);
        // The helper can release its display if this host process is killed.
        if (Build.VERSION.SDK_INT >= 18) result.putBinder("host", HOST_LIFETIME);
        return result;
    }

    private static final IBinder HOST_LIFETIME = new Binder();
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(Uri u) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri u, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
}
