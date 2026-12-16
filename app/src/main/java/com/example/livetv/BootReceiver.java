package com.example.livetv;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 开机后自动打开播放画面 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        boolean mounted = Intent.ACTION_MEDIA_MOUNTED.equals(action);
        // U 盘挂载通知：只在开机后 5 分钟内当作「开机」，平常插拔 U 盘不会自己跳出来
        if (mounted && android.os.SystemClock.elapsedRealtime() > 5 * 60 * 1000) return;
        context.getSharedPreferences("boot", Context.MODE_PRIVATE).edit()
                .putLong(mounted ? "mountAt" : "bootAt", System.currentTimeMillis()).apply();
        KeepAliveService.startFromBoot(context);   // 开机后持续确保播放画面在最前面
        KeepAliveService.launch(context);
    }
}
