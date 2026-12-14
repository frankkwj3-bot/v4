package com.example.livetv;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.accessibility.AccessibilityEvent;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 辅助功能服务：电视开机时由系统自动启动（不受厂商「自启动」限制），
 * 然后把播放画面打开；开机后几分钟内，只要电视主页跑到前面，就再把播放画面叫回来。
 */
public class AutoStartService extends AccessibilityService {

    private long connectedAt;
    private final Set<String> homePackages = new HashSet<>();

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        connectedAt = SystemClock.elapsedRealtime();
        getSharedPreferences("boot", MODE_PRIVATE).edit()
                .putLong("accAt", System.currentTimeMillis()).apply();

        Intent h = new Intent(Intent.ACTION_MAIN);
        h.addCategory(Intent.CATEGORY_HOME);
        List<ResolveInfo> list = getPackageManager().queryIntentActivities(h, PackageManager.MATCH_DEFAULT_ONLY);
        for (ResolveInfo r : list) {
            if (!getPackageName().equals(r.activityInfo.packageName)) homePackages.add(r.activityInfo.packageName);
        }

        KeepAliveService.startFromBoot(this);
        KeepAliveService.launch(this);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e == null || e.getPackageName() == null) return;
        // 开机后 3 分钟内，电视主页一出现就切回播放画面
        if (SystemClock.elapsedRealtime() - connectedAt > 180000) return;
        if (homePackages.contains(e.getPackageName().toString()) && !MainActivity.visible
                && !MainActivity.userExited) {
            KeepAliveService.launch(this);
        }
    }

    @Override
    public void onInterrupt() {
    }

    /** 这个辅助功能是否已打开 */
    static boolean isEnabled(Context c) {
        try {
            String s = Settings.Secure.getString(c.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            return s != null && s.contains(c.getPackageName() + "/");
        } catch (Exception e) {
            return false;
        }
    }
}
