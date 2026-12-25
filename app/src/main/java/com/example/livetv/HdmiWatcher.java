package com.example.livetv;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * V-22：HDMI 有讯号进来时，自动切到 HDMI 画面；HDMI 讯号没了，自动回到直播。
 *
 * 用 Android 电视的「电视输入框架」(TvInputManager) 看各个 HDMI 输入的状态：
 *   CONNECTED = 有讯号 / 外接设备开着；STANDBY 或 DISCONNECTED = 没讯号。
 * 每台电视回报的准确度不同（有些只要插着线就算 CONNECTED），所以可以在功能选单里关掉。
 */
class HdmiWatcher {

    static volatile boolean active = false;        // 目前正在看 HDMI
    static volatile String activeName = "";
    static final String PREF = "hdmi";

    private final Context ctx;
    private final Handler h = new Handler(Looper.getMainLooper());
    private TvInputManager tim;
    private final Map<String, Integer> last = new HashMap<>();
    private String activeId = null;
    private boolean started = false;

    HdmiWatcher(Context c) {
        ctx = c.getApplicationContext();
    }

    static boolean enabled(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean("auto", true);
    }

    static void setEnabled(Context c, boolean on) {
        c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putBoolean("auto", on).apply();
        if (!on) active = false;
    }

    /** 这台电视有没有 HDMI 输入可以监看 */
    static boolean supported(Context c) {
        if (Build.VERSION.SDK_INT < 21) return false;
        try {
            TvInputManager t = (TvInputManager) c.getSystemService(Context.TV_INPUT_SERVICE);
            if (t == null) return false;
            for (TvInputInfo i : t.getTvInputList()) if (isHdmi(i)) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean isHdmi(TvInputInfo i) {
        return i.isPassthroughInput() && i.getType() == TvInputInfo.TYPE_HDMI;
    }

    void start() {
        if (started || Build.VERSION.SDK_INT < 21) return;
        try {
            tim = (TvInputManager) ctx.getSystemService(Context.TV_INPUT_SERVICE);
        } catch (Throwable ignored) {
        }
        if (tim == null) return;
        started = true;
        try {
            tim.registerCallback(new TvInputManager.TvInputCallback() {
                @Override
                public void onInputStateChanged(String inputId, int state) {
                    check();
                }
            }, h);
        } catch (Throwable ignored) {
        }
        h.postDelayed(poll, 20000);   // 开机 20 秒后开始看（等电视稳定）
    }

    void stop() {
        h.removeCallbacksAndMessages(null);
        started = false;
    }

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            check();
            h.postDelayed(this, 3000);
        }
    };

    private void check() {
        if (tim == null || !enabled(ctx)) {
            last.clear();
            return;
        }
        List<TvInputInfo> list;
        try {
            list = tim.getTvInputList();
        } catch (Throwable e) {
            return;
        }
        for (TvInputInfo i : list) {
            if (!isHdmi(i)) continue;
            String id = i.getId();
            int st;
            try {
                st = tim.getInputState(id);
            } catch (Throwable e) {
                continue;
            }
            Integer prev = last.put(id, st);
            boolean on = st == TvInputManager.INPUT_STATE_CONNECTED;
            boolean wasOn = prev != null && prev == TvInputManager.INPUT_STATE_CONNECTED;

            if (on && !wasOn && activeId == null) {
                switchTo(i);                      // 新的 HDMI 讯号来了
            } else if (!on && id.equals(activeId)) {
                backToLive();                     // 正在看的 HDMI 讯号没了
            }
        }
    }

    private void switchTo(TvInputInfo i) {
        try {
            Intent it = new Intent(Intent.ACTION_VIEW,
                    TvContract.buildChannelUriForPassthroughInput(i.getId()));
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_USER_ACTION);
            CharSequence label = i.loadLabel(ctx);
            activeName = label == null ? "HDMI" : label.toString();
            activeId = i.getId();
            active = true;
            ctx.startActivity(it);
            toast("HDMI 有讯号，切换到 " + activeName + "（HDMI 关掉后会自动回到直播）");
        } catch (Throwable e) {
            activeId = null;
            active = false;
        }
    }

    private void backToLive() {
        activeId = null;
        active = false;
        toast("HDMI 讯号没了，回到无上师电视台直播");
        KeepAliveService.launch(ctx);
    }

    private void toast(final String s) {
        h.post(new Runnable() {
            @Override
            public void run() {
                try {
                    Toast.makeText(ctx, s, Toast.LENGTH_LONG).show();
                } catch (Exception ignored) {
                }
            }
        });
    }
}
