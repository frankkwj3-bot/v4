package com.example.livetv;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/**
 * 在背景常駐：電視從待機喚醒（螢幕亮起）時，自動把播放畫面叫回來。
 * 很多電視按電源鍵只是進入待機，不會真正重新開機，所以收不到開機廣播。
 */
public class KeepAliveService extends Service {

    static final String CHANNEL = "livetv";
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final BroadcastReceiver screenOn = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            MainActivity.userExited = false;   // 待機喚醒：恢復自動播放
            guard(60000);   // 螢幕亮起後 1 分鐘內，確保播放畫面在最前面
        }
    };

    private long guardUntil = 0;
    private Heartbeat heartbeat;
    private HdmiWatcher hdmi;

    /** 在接下來一段時間內，每 5 秒檢查一次：播放畫面不在最前面就把它叫回來。
     *  因為有些電視開機後，系統主頁會比我們晚出現，把播放畫面蓋住。 */
    private void guard(long durationMs) {
        guardUntil = android.os.SystemClock.elapsedRealtime() + durationMs;
        handler.removeCallbacks(guardTask);
        handler.postDelayed(guardTask, 5000);
    }

    private final Runnable guardTask = new Runnable() {
        @Override
        public void run() {
            if (!MainActivity.visible && !MainActivity.userExited && !HdmiWatcher.active) launch(KeepAliveService.this);
            if (android.os.SystemClock.elapsedRealtime() < guardUntil) {
                handler.postDelayed(this, 5000);
            }
        }
    };

    /** V-20：每 30 秒看一次有沒有插著隨身碟，有 LiveTV 資料夾就自動複製到電視 */
    private final Runnable usbCheck = new Runnable() {
        @Override
        public void run() {
            UsbCopier.checkAsync(KeepAliveService.this);
            handler.postDelayed(this, 30000);
        }
    };

    static void startFromBoot(Context c) {
        Intent i = new Intent(c, KeepAliveService.class);
        i.putExtra("boot", true);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception ignored) {
        }
    }

    static void start(Context c) {
        Intent i = new Intent(c, KeepAliveService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception ignored) {
        }
    }

    static void launch(Context c) {
        Intent a = new Intent(c, MainActivity.class);
        a.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        try {
            c.startActivity(a);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "自動播放", NotificationManager.IMPORTANCE_MIN));
            b = new Notification.Builder(this, CHANNEL);
        } else {
            b = new Notification.Builder(this);
        }
        Notification n = b.setContentTitle("無上師電視台")
                .setContentText("自動播放待命中")
                .setSmallIcon(R.drawable.ic_tv)
                .build();
        startForeground(1, n);

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_USER_PRESENT);
        registerReceiver(screenOn, f);

        heartbeat = new Heartbeat(this);   // V-16 心跳報告
        heartbeat.start();
        hdmi = new HdmiWatcher(this);   // V-22 HDMI 自動切換
        hdmi.start();
        handler.postDelayed(usbCheck, 15000);   // V-20 隨身碟自動複製
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getBooleanExtra("boot", false)) {
            guard(180000);   // 開機後 3 分鐘內，確保播放畫面在最前面
        }
        return START_STICKY;   // 被系統關掉後會自動重啟
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (heartbeat != null) heartbeat.stop();
        if (hdmi != null) hdmi.stop();
        try {
            unregisterReceiver(screenOn);
        } catch (Exception ignored) {
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
