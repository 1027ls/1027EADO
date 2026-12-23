package cn.eado1027.phone;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.Build;

final class OwnerNotifications {
    static boolean post(Context c,String scope,int id,String title,String message,Class<?> destination) {
        if (Build.VERSION.SDK_INT>=33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) return false;
        NotificationManager service = c.getSystemService(NotificationManager.class);
        if (service == null || !service.areNotificationsEnabled()) return false;
        String channel = "owner-" + id;
        try {
            service.createNotificationChannel(new NotificationChannel(channel,title,NotificationManager.IMPORTANCE_DEFAULT));
            if (service.getNotificationChannel(channel).getImportance()==NotificationManager.IMPORTANCE_NONE) return false;
            Intent view = new Intent(c,destination).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
            view.putExtra("notificationScope",scope);
            PendingIntent open = PendingIntent.getActivity(c,id ^ scope.hashCode(),view,
                    PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
            service.notify(scope,id,new Notification.Builder(c,channel).setSmallIcon(R.drawable.ic_eado)
                    .setContentTitle(title).setContentText(message).setAutoCancel(true)
                    .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(open).build());
            return true;
        } catch (RuntimeException denied) { return false; }
    }

    static void request(Activity activity) {
        if (Build.VERSION.SDK_INT>=33 && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)
            activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},7236);
    }
}
