package com.example.livetv;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 開機後自動開啟播放畫面 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        boolean mounted = Intent.ACTION_MEDIA_MOUNTED.equals(action);
        // 隨身碟掛載通知：只在開機後 5 分鐘內當作「開機」，平常插拔隨身碟不會自己跳出來
        if (mounted && android.os.SystemClock.elapsedRealtime() > 5 * 60 * 1000) return;
        context.getSharedPreferences("boot", Context.MODE_PRIVATE).edit()
                .putLong(mounted ? "mountAt" : "bootAt", System.currentTimeMillis()).apply();
        KeepAliveService.startFromBoot(context);   // 開機後持續確保播放畫面在最前面
        KeepAliveService.launch(context);
    }
}
