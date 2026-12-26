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
 * V-22：HDMI 有訊號進來時，自動切到 HDMI 畫面；HDMI 訊號沒了，自動回到直播。
 *
 * 用 Android 電視的「電視輸入框架」(TvInputManager) 看各個 HDMI 輸入的狀態：
 *   CONNECTED = 有訊號 / 外接裝置開著；STANDBY 或 DISCONNECTED = 沒訊號。
 * 每臺電視回報的準確度不同（有些只要插著線就算 CONNECTED），所以可以在功能選單裡關掉。
 */
class HdmiWatcher {

    static volatile boolean active = false;        // 目前正在看 HDMI
    static volatile String activeName = "";
    static volatile String lastError = null;     // 上次自動切換失敗的原因（顯示在播放情況報告）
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

    /** 這臺電視有沒有 HDMI 輸入可以監看 */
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

    /** 給「播放情況報告」用：列出每個 HDMI 的狀態，方便判斷這台電視能不能自動切換 */
    static String statusText(Context c) {
        if (!enabled(c)) return "HDMI 自動切換：關";
        StringBuilder b = new StringBuilder("HDMI：");
        try {
            TvInputManager t = (TvInputManager) c.getSystemService(Context.TV_INPUT_SERVICE);
            int n = 0;
            if (t != null) {
                for (TvInputInfo i : t.getTvInputList()) {
                    if (!isHdmi(i)) continue;
                    if (n++ > 0) b.append("、");
                    CharSequence l = i.loadLabel(c);
                    b.append(l == null ? "HDMI" : l).append(" ");
                    String st;
                    try {
                        int v = t.getInputState(i.getId());
                        st = v == TvInputManager.INPUT_STATE_CONNECTED ? "有訊號"
                                : v == TvInputManager.INPUT_STATE_CONNECTED_STANDBY ? "待機" : "沒訊號";
                    } catch (Throwable e) {
                        st = "狀態不明";
                    }
                    b.append(st);
                }
            }
            if (n == 0) return "HDMI：這台電視不回報 HDMI 狀態，無法自動切換";
        } catch (Throwable e) {
            return "HDMI：這台電視不回報 HDMI 狀態，無法自動切換";
        }
        if (active) b.append("（正在播 HDMI）");
        if (lastError != null) b.append("\n上次自動切換失敗：").append(lastError);
        return b.toString();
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
        h.postDelayed(poll, 20000);   // 開機 20 秒後開始看（等電視穩定）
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
                switchTo(i);                      // 新的 HDMI 訊號來了
            } else if (!on && id.equals(activeId)) {
                if (active) backToLive();          // 正在看的 HDMI 訊號沒了
                else activeId = null;              // 之前切換失敗的那個，訊號沒了就清掉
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
            if (it.resolveActivity(ctx.getPackageManager()) == null) {
                lastError = "這台電視沒有接受切換 HDMI 的程式";
                toast("HDMI 有訊號，但這台電視不接受自動切換，請用遙控器切換訊號源");
                activeId = i.getId();   // 記住，免得一直重試；訊號沒了再清掉
                return;
            }
            activeId = i.getId();
            active = true;
            ctx.startActivity(it);
            lastError = null;
            toast("HDMI 有訊號，切換到 " + activeName + "（HDMI 關掉後會自動回到直播）");
        } catch (Throwable e) {
            lastError = "切換失敗（" + e.getClass().getSimpleName() + "）";
            activeId = i.getId();
            active = false;
        }
    }

    private void backToLive() {
        activeId = null;
        active = false;
        toast("HDMI 訊號沒了，回到無上師電視台直播");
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
