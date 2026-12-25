package com.example.livetv;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * V-19：Android 10 以上（例如 Sony Google TV）截取画面前，
 * 系统规定一定要先有一个「截取画面」类型的前台服务，否则大字幕出不来。
 * Android 9 以下用不到，但开着也不影响。
 */
public class CaptureService extends Service {

    static final String CHANNEL = "livetv_capture";
    static volatile boolean running = false;

    static void start(Context c) {
        if (Build.VERSION.SDK_INT < 29) return;   // Android 9 以下不需要
        try {
            Intent i = new Intent(c, CaptureService.class);
            c.startForegroundService(i);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "大字幕", NotificationManager.IMPORTANCE_MIN));
            b = new Notification.Builder(this, CHANNEL);
        } else {
            b = new Notification.Builder(this);
        }
        Notification n = b.setContentTitle("无上师电视台")
                .setContentText("大字幕运作中")
                .setSmallIcon(R.drawable.ic_tv)
                .build();
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            } else {
                startForeground(2, n);
            }
            running = true;
        } catch (Exception e) {
            running = false;
            stopSelf();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
