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
 * 輔助功能服務：電視開機時由系統自動啟動（不受廠商「自啟動」限制），
 * 然後把播放畫面開啟；開機後幾分鐘內，只要電視主頁跑到前面，就再把播放畫面叫回來。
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
        // 開機後 3 分鐘內，電視主頁一出現就切回播放畫面
        if (SystemClock.elapsedRealtime() - connectedAt > 180000) return;
        if (homePackages.contains(e.getPackageName().toString()) && !MainActivity.visible
                && !MainActivity.userExited) {
            KeepAliveService.launch(this);
        }
    }

    @Override
    public void onInterrupt() {
    }

    /** 這個輔助功能是否已開啟 */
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
