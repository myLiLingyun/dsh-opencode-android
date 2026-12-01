package io.github.mylilingyun.dshopencode;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/** Foreground service that keeps the local runtime alive and restores it after restarts. */
public final class RuntimeService extends Service {
    public static final String ACTION_START = "io.github.mylilingyun.dshopencode.action.START";
    public static final String ACTION_STOP_ALL = "io.github.mylilingyun.dshopencode.action.STOP_ALL";
    private static final String CHANNEL_ID = "runtime";
    private static final int NOTIFICATION_ID = 42;

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForegroundCompat();
        RuntimeController controller = RuntimeController.get(this);
        if (intent != null && ACTION_STOP_ALL.equals(intent.getAction())) {
            controller.stopAll();
            return START_STICKY;
        }
        controller.ensureRuntime();
        controller.restore();
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void startForegroundCompat() {
        Notification notification = buildNotification();
        boolean needsType = Build.VERSION.SDK_INT >= 34
                && getApplicationInfo().targetSdkVersion >= 34;
        if (needsType) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                "本地服务", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("保持 DSH / OpenCode 后台服务运行");
        channel.setShowBadge(false);
        nm.createNotificationChannel(channel);
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) piFlags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent content = PendingIntent.getActivity(this, 1, open, piFlags);

        Intent stop = new Intent(this, RuntimeService.class);
        stop.setAction(ACTION_STOP_ALL);
        PendingIntent stopIntent = PendingIntent.getService(this, 2, stop, piFlags);

        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            b = new Notification.Builder(this, CHANNEL_ID);
        } else {
            b = new Notification.Builder(this);
        }
        b.setContentTitle(getString(R.string.notif_title))
                .setContentText(getString(R.string.notif_text))
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentIntent(content)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.stat_sys_download_done),
                        getString(R.string.notif_stop), stopIntent).build());
        if (Build.VERSION.SDK_INT >= 21) b.setCategory(Notification.CATEGORY_SERVICE);
        return b.build();
    }
}
