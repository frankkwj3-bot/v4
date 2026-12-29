package com.example.livetv;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

public class MainActivity extends Activity {

    // ===================== 設定區 =====================
    /** 無上師電視台 YouTube 直播頻道 (Live SupremeMasterTV) */
    static final String CHANNEL_ID = "UC2dULJJ_G6TTNjsunSxP7ag";

    /** 左邊「放大鏡」：只把最左邊那行繁體中文字幕放大，直播畫面本身大小不變。
     *  遙控器：上/下 = 字幕大小，左/右 = 對準字幕位置，確定 = 開/關放大鏡。會自動記住。 */
    // V-39 預設值：照 2026-12-26 在電視上調好的位置（放大 2.1 倍｜位置 7.5%｜框寬 3.4%｜上下 4%）
    static final float DEFAULT_MAG_SCALE = 2.1f;   // 放大倍數
    static final float DEFAULT_MAG_W = 0.034f;     // 框的寬度：只框住繁體那一行
    static final float DEFAULT_MAG_Y = 0.04f;      // 往上裁掉多少（越小，字越往下）
    // V-50 下方英文字幕放大框：英文那一行在影片中的位置（比例）
    static final float DEFAULT_EN_X = 0.115f;      // 左邊
    static final float DEFAULT_EN_Y = 0.56f;       // 上邊
    static final float DEFAULT_EN_W = 0.33f;       // 擷取寬度
    static final float DEFAULT_EN_H = 0.045f;      // 擷取高度（大約一行）
    float enX, enY, enW, enH;
    boolean enOn;

    // V-51 選擇要放大的語言
    // 左邊直排：繁體、簡體、日文、韓文，每一排相隔約畫面寬 3.3%
    static final String[] MAG_LANGS = {"繁體中文", "簡體中文", "日文", "韓文"};
    static final float MAG_LANG_STEP = 0.033f;
    int magLang;
    // 下方橫排：左欄、右欄各最多 15 行，每行高約 3.7%；右欄在左欄右邊約 41.5%
    static final int EN_ROWS = 15;
    static final float EN_LINE_H = 0.037f;
    static final float EN_COL_STEP = 0.415f;
    static final String[] EN_HINT_L = {"英文", "德文", "法文", "西班牙文", "葡萄牙文", "印尼文",
            "烏克蘭文", "保加利亞文", "泰盧固文", "旁遮普文", "泰文", "其他語言", "其他語言", "其他語言", "其他語言"};
    static final String[] EN_HINT_R = {"越南文", "印尼 / 馬來文", "匈牙利文", "波蘭文", "羅馬尼亞文",
            "義大利 / 捷克文", "蒙古文", "俄文", "印地文", "波斯文", "阿拉伯文", "其他語言", "其他語言", "其他語言", "其他語言"};
    int enLine;   // 0～14 左欄第 1～15 行，15～29 右欄第 1～15 行

    // ===== V-53：自動跟蹤高低 =====
    boolean enTrack = true;
    boolean leftCut = true;    // V-54：左邊大字幕自動切掉下方橫排字幕
    float trackDy = 0f;        // 自動跟蹤造成的上下偏移（不存檔）
    private float pendDy = 0f;
    private int pendCount = 0;

    /** 截圖找到各行位置後：把放大框貼到「離目前最近的那一行」 */
    private final ScreenMirror.LineListener lineListener = new ScreenMirror.LineListener() {
        @Override
        public void onLines(float[] c, float blockTop) {
            // V-54：左邊大字幕只放大到下方橫排字幕的上面，下面的英文不會跑進來
            if (leftCut) mirror.setLeftBottom(blockTop);
            if (!enOn || !enTrack || c.length == 0) return;
            if (menuView != null && menuView.getVisibility() == View.VISIBLE) return;
            if (adjustMode == 3 || adjustMode == 4) return;
            float cur = enY + trackDy + enH / 2f, best = -1f, bd = 1f;
            for (float v : c) {
                float d = Math.abs(v - cur);
                if (d < bd) { bd = d; best = v; }
            }
            if (best < 0 || bd > EN_LINE_H * 0.7f) { pendCount = 0; return; }
            float ndy = clamp(best - enH / 2f - enY, -EN_LINE_H * 4f, EN_LINE_H * 4f);
            if (Math.abs(ndy - trackDy) < 0.004f) { pendCount = 0; return; }
            // 連續兩次都一樣才移動，免得框一直跳
            if (pendCount > 0 && Math.abs(ndy - pendDy) < 0.006f) {
                trackDy = ndy;
                pendCount = 0;
                refreshMag();
            } else {
                pendDy = ndy;
                pendCount = 1;
            }
        }
    };

    String enLineName() {
        int col = enLine / EN_ROWS, row = enLine % EN_ROWS;
        return (col == 0 ? "左欄" : "右欄") + "第 " + (row + 1) + " 行（通常是"
                + (col == 0 ? EN_HINT_L[row] : EN_HINT_R[row]) + "）";
    }

    /** 左右鍵 / 確定：換左邊要放大的直排語言（位置跟著平移，已調好的對準保留） */
    private void stepMagLang(int d) {
        int n = (magLang + d + MAG_LANGS.length) % MAG_LANGS.length;
        magX = Math.round((magX + (n - magLang) * MAG_LANG_STEP) * 1000f) / 1000f;
        magLang = n;
        getPreferences(MODE_PRIVATE).edit().putInt("magLang", magLang).putFloat("mx3", magX).apply();
        refreshMag();
        Toast.makeText(this, "左邊放大：" + MAG_LANGS[magLang], Toast.LENGTH_SHORT).show();
    }

    /** 左右鍵 / 確定：換下方要放大的那一行 */
    private void stepEnLine(int d) {
        int total = EN_ROWS * 2;
        int n = (enLine + d + total) % total;
        int oc = enLine / EN_ROWS, orow = enLine % EN_ROWS;
        int nc = n / EN_ROWS, nrow = n % EN_ROWS;
        enX = clamp(Math.round((enX + (nc - oc) * EN_COL_STEP) * 1000f) / 1000f, 0f, 0.9f);
        enY = clamp(Math.round((enY + (nrow - orow) * EN_LINE_H) * 1000f) / 1000f, 0f, 0.95f);
        enLine = n;
        trackDy = 0f;
        getPreferences(MODE_PRIVATE).edit().putInt("enLine", enLine)
                .putFloat("ex1", enX).putFloat("ey1", enY).apply();
        refreshMag();
        Toast.makeText(this, "下方放大：" + enLineName(), Toast.LENGTH_SHORT).show();
    }
    static final float DEFAULT_MAG_X = 0.075f;     // 繁體字幕在畫面左邊的位置（畫面寬度的比例）
    // =================================================

    static final String ORIGIN = "https://livetv.local";
    // V-80：連接網址可以在功能選單設定。YouTube 網址 → 原來的嵌入播放（省資源）；
    // 其他網址（例如無上師官網）→ 網頁模式（比較吃資源，512MB 的電視可能跑不動）
    static final String DEFAULT_URL = "https://www.youtube.com/watch?v=ZzWBpGwKoaI";
    static final String SITE_URL_EXAMPLE = "https://suprememastertv.com/ch1/max/";
    String liveUrl = DEFAULT_URL;
    String videoId = "ZzWBpGwKoaI";
    String FALLBACK_URL = "https://m.youtube.com/watch?v=ZzWBpGwKoaI";
    String SITE_URL = DEFAULT_URL;
    boolean siteMode = false;

    /** 從 YouTube 網址取出影片 ID；不是 YouTube 回傳 null */
    static String youtubeId(String url) {
        try {
            Uri u = Uri.parse(url.trim());
            String host = u.getHost() == null ? "" : u.getHost().toLowerCase();
            String id = null;
            if (host.equals("youtu.be")) id = u.getLastPathSegment();
            else if (host.equals("youtube.com") || host.endsWith(".youtube.com")) {
                id = u.getQueryParameter("v");
                java.util.List<String> seg = u.getPathSegments();
                if (id == null && seg.size() >= 2 && ("live".equals(seg.get(0)) || "embed".equals(seg.get(0))
                        || "shorts".equals(seg.get(0)))) id = seg.get(1);
            }
            if (id != null && id.matches("[A-Za-z0-9_-]{6,20}")) return id;
        } catch (Exception ignored) {
        }
        return null;
    }

    private void applyLiveUrl(String url) {
        liveUrl = url;
        String id = youtubeId(url);
        siteMode = id == null;
        if (id != null) videoId = id;
        FALLBACK_URL = "https://m.youtube.com/watch?v=" + videoId;
        SITE_URL = url;
        siteJs = null;
        embedFails = 0;
    }

    static final long CHECK_EVERY_MS = 30000;   // 每 30 秒檢查一次
    static final long STALL_LIMIT_MS = 90000;   // 超過 90 秒沒在播放就重新載入

    private final Handler handler = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private WebView web;
    private View customView;

    private boolean fallback = false;   // true = 改用 YouTube 手機網頁播放
    private int embedFails = 0;
    private int fallbackStalls = 0;
    private long lastPlaying;

    private float magScale;
    private float magX;
    private float magW;
    private float magY;

    // ---------- 截圖放大鏡（參考 V10.exe） ----------
    static final int REQ_CAPTURE = 77;
    private ScreenMirror mirror;
    private boolean mirrorMode;          // true = 截圖放大（同步），false = 雙播放器
    private boolean mirrorDenied = false; // 這次沒被允許截圖，就暫時改用雙播放器
    private boolean requestingCapture = false;

    // ---------- 備用影片：直播訊號太弱時改播隨身碟影片 ----------
    static final long STALL_TO_BACKUP_MS = 25000;     // 直播停住超過 25 秒就切備用影片
    static final long RETRY_LIVE_EVERY_MS = 180000;   // 每 3 分鐘試一次直播
    static final long TRIAL_TIMEOUT_MS = 90000;       // 試播 90 秒還不到 480p 就繼續備用影片
    private BackupPlayer backup;
    private boolean inBackup = false;
    private boolean trialLive = false;                // 正在背景偷偷試播直播（靜音）
    private boolean warnedNoBackup = false;
    private boolean requestingPerm = false;
    private boolean askedPerm = false;
    private boolean magOn;

    private boolean askedHome = false;

    /** 播放畫面是否正顯示在最前面（給背景服務判斷用） */
    static volatile boolean visible = false;
    static volatile boolean nowBackup = false;      // 心跳報告用：是否在播備用影片
    static volatile long lastPlayingAt = 0;         // 心跳報告用：最後一次回報正在播放的時間

    /** 使用者用返回鍵主動退出了（暫停自動拉回） */
    static volatile boolean userExited = false;
    static volatile boolean userPaused = false;   // V-38：有人按了暫停

    private int backTaps = 0;
    private long firstBackTap = 0;

    // ---------- 生命週期 ----------

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_FULLSCREEN);

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        web.setFocusable(false);   // 遙控器方向鍵不會點到網頁上的東西
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        mirror = new ScreenMirror(this, root);
        backup = new BackupPlayer(this, root);
        blueFilter = new View(this);
        blueFilter.setClickable(false);
        blueFilter.setFocusable(false);
        root.addView(blueFilter, new FrameLayout.LayoutParams(-1, -1));
        blueLevel = getPreferences(MODE_PRIVATE).getInt("blue", 0);
        applyBlue();

        KeepAliveService.start(this);
        magScale = getPreferences(MODE_PRIVATE).getFloat("ms3", DEFAULT_MAG_SCALE);
        magX = getPreferences(MODE_PRIVATE).getFloat("mx3", DEFAULT_MAG_X);
        magW = getPreferences(MODE_PRIVATE).getFloat("mw3", DEFAULT_MAG_W);
        magY = getPreferences(MODE_PRIVATE).getFloat("my3", DEFAULT_MAG_Y);
        mirrorMode = true;   // V-18：取消雙播放器（太耗資源），只用截圖放大
        magOn = getPreferences(MODE_PRIVATE).getBoolean("magOn3", true);   // 預設：一開始就有大字幕
        enOn = getPreferences(MODE_PRIVATE).getBoolean("enOn1", true);     // V-50 預設：下方英文放大也開
        enX = getPreferences(MODE_PRIVATE).getFloat("ex1", DEFAULT_EN_X);
        enY = getPreferences(MODE_PRIVATE).getFloat("ey1", DEFAULT_EN_Y);
        enW = getPreferences(MODE_PRIVATE).getFloat("ew1", DEFAULT_EN_W);
        enH = getPreferences(MODE_PRIVATE).getFloat("eh1", DEFAULT_EN_H);
        magLang = getPreferences(MODE_PRIVATE).getInt("magLang", 0);
        enLine = getPreferences(MODE_PRIVATE).getInt("enLine", 0);
        // V-53：舊版每欄 11 行，換算成每欄 15 行的編號
        if (getPreferences(MODE_PRIVATE).getInt("enRows", 11) != EN_ROWS) {
            enLine = (enLine / 11) * EN_ROWS + enLine % 11;
            getPreferences(MODE_PRIVATE).edit().putInt("enRows", EN_ROWS).putInt("enLine", enLine).apply();
        }
        if (enLine >= EN_ROWS * 2) enLine = 0;
        enTrack = getPreferences(MODE_PRIVATE).getBoolean("enTrack", true);
        leftCut = getPreferences(MODE_PRIVATE).getBoolean("leftCut", true);
        helpEn = getPreferences(MODE_PRIVATE).getBoolean("helpEn", false);
        applyLiveUrl(getPreferences(MODE_PRIVATE).getString("liveUrl", DEFAULT_URL));
        if (getPreferences(MODE_PRIVATE).getBoolean("pauseAfterReset", false)) {
            getPreferences(MODE_PRIVATE).edit().remove("pauseAfterReset").apply();
            handler.postDelayed(new Runnable() {
                int tries = 0;
                @Override
                public void run() {
                    // 等直播載入、放大框排好再暫停
                    if (!userPaused && !inBackup && !fallback) togglePause();
                    else if (inBackup && ++tries < 6) handler.postDelayed(this, 5000);
                }
            }, 12000);
        }
        setupWebView();
        showWebViewVersion();
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                showAutoStartStatus();
            }
        }, 4000);
    }

    /** 開啟時在畫面下方顯示 WebView 版本，方便排查問題 */
    private void showWebViewVersion() {
        String ver = "未知";
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                android.content.pm.PackageInfo p = WebView.getCurrentWebViewPackage();
                if (p != null) ver = p.versionName;
            }
        } catch (Exception ignored) {
        }
        Toast.makeText(this, "WebView 版本：" + ver, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onStart() {
        super.onStart();
        loadPlayer();
        startMirrorIfNeeded();
        handler.removeCallbacks(watchdog);
        handler.postDelayed(watchdog, CHECK_EVERY_MS);
        handler.removeCallbacks(stallCheck);
        handler.postDelayed(stallCheck, 5000);
    }

    @Override
    protected void onResume() {
        super.onResume();
        visible = true;
        userExited = false;
        HdmiWatcher.active = false;   // 回到直播畫面了
        hideSystemBars();
        web.onResume();
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                askToBeHome();
            }
        }, 8000);
    }

    /** 本 App 是不是電視的「主頁」 */
    private boolean isDefaultHome() {
        Intent h = new Intent(Intent.ACTION_MAIN);
        h.addCategory(Intent.CATEGORY_HOME);
        android.content.pm.ResolveInfo r = getPackageManager()
                .resolveActivity(h, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
        return r != null && r.activityInfo != null && getPackageName().equals(r.activityInfo.packageName);
    }

    /** 開機自動播放還沒設好的話，詢問要不要設定開機主頁 */
    private void askToBeHome() {
        if (askedHome || isFinishing() || isDefaultHome() || AutoStartService.isEnabled(this)) return;
        if (android.os.Build.VERSION.SDK_INT >= 29) return;   // Google TV 等新版 Android 不能設主頁，不必問
        // 已經能開機自動播放（收過開機或隨身碟通知），或按過「不要再顯示」，就不再自動跳出
        android.content.SharedPreferences b = getSharedPreferences("boot", MODE_PRIVATE);
        if (b.getLong("bootAt", 0) > 0 || b.getLong("mountAt", 0) > 0
                || getPreferences(MODE_PRIVATE).getBoolean("noHomeAsk", false)) return;
        askedHome = true;
        showHomeSetupDialog();
    }

    /** 設定開機主頁的說明視窗（遙控器選單鍵也會叫出來） */
    private void showHomeSetupDialog() {
        if (isFinishing()) return;
        if (isDefaultHome()) {
            Toast.makeText(this, "已經是開機主頁了，通電就會自動播放", Toast.LENGTH_LONG).show();
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("設定開機主頁")
                .setMessage("要讓電視一通電就直接播放，把「無上師電視台」設為主頁。\n\n"
                        + "按「去設定」後：\n"
                        + "．如果跳出「選擇主頁」，選「無上師電視台」，有「一律」就選「一律」。\n"
                        + "．如果進到設定畫面，找「主頁 / 桌面 / Home」，改成「無上師電視台」。\n\n"
                        + "另一個方法：直接按遙控器的主頁鍵（房子圖案），若跳出「選擇主頁」，選「無上師電視台」和「一律」。\n\n"
                        + "（隨時可長按確定進入功能選單，選「設定開機主頁」再叫出這個視窗）")
                .setPositiveButton("去設定", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        openHomeSettings();
                    }
                })
                .setNegativeButton("不要再顯示", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        getPreferences(MODE_PRIVATE).edit().putBoolean("noHomeAsk", true).apply();
                    }
                })
                .setNeutralButton("以後再說", null)
                .show();
    }

    /** 開啟時顯示開機自動播放的狀態，方便排查 */
    private void showAutoStartStatus() {
        android.content.SharedPreferences p = getSharedPreferences("boot", MODE_PRIVATE);
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("MM/dd HH:mm", java.util.Locale.US);
        long boot = p.getLong("bootAt", 0), acc = p.getLong("accAt", 0), mnt = p.getLong("mountAt", 0);
        String msg = "開機通知：" + (boot > 0 ? f.format(new java.util.Date(boot)) : "從未收到")
                + "\n隨身碟通知：" + (mnt > 0 ? f.format(new java.util.Date(mnt)) : "從未收到")
                + "\n輔助功能：" + (AutoStartService.isEnabled(this) ? "已開啟" : "未開啟")
                + (acc > 0 ? "（上次 " + f.format(new java.util.Date(acc)) + "）" : "");
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }

    private void openHomeSettings() {
        // 1. 系統的「主頁 App」設定畫面（大多數 Android 有）
        try {
            Intent i = new Intent(Settings.ACTION_HOME_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            return;
        } catch (Exception ignored) {
        }
        // 2. 直接叫出「選擇主頁」清單
        try {
            Intent h = new Intent(Intent.ACTION_MAIN);
            h.addCategory(Intent.CATEGORY_HOME);
            Intent chooser = Intent.createChooser(h, "選擇主頁");
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(chooser);
            return;
        } catch (Exception ignored) {
        }
        // 3. 退而求其次：開啟系統設定，讓使用者自己找
        try {
            startActivity(new Intent(Settings.ACTION_SETTINGS));
            Toast.makeText(this, "請在設定裡找「主頁 / 桌面 / Home」，改成「無上師電視台」", Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "這臺電視找不到主頁設定，可能要用電腦設定", Toast.LENGTH_LONG).show();
        }
    }

    /** 使用者按了遙控器的「主頁」鍵（Sony 的 HOME）：回到電視主頁，暫停自動拉回，直到下次開機或待機喚醒 */
    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (!HdmiWatcher.active) {
            userExited = true;
            Toast.makeText(this, "已回到電視主頁。要看直播：在主頁開啟「無上師電視台」，或關機再開", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onPause() {
        if (!requestingCapture && !requestingPerm) visible = false;   // 授權視窗出現時，不算離開
        super.onPause();
    }

    @Override
    protected void onStop() {
        // 離開畫面（例如進入設定）時停止播放，回來時重新載入
        handler.removeCallbacksAndMessages(null);
        if (inBackup) {
            backup.stop();
            inBackup = false;
            nowBackup = false;
            trialLive = false;
        }
        if (!requestingCapture && !requestingPerm) {
            mirror.stop();
            mirror.hide(web);
        }
        web.loadUrl("about:blank");
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (mirror != null) mirror.stop();
        if (web != null) {
            root.removeView(web);
            web.destroy();
        }
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    // ---------- WebView ----------

    private void setupWebView() {
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);   // 允許有聲自動播放
        s.setSupportMultipleWindows(false);             // 不開新視窗
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);

        web.addJavascriptInterface(new Bridge(), "Android");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return blockNavigation(url);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return blockNavigation(request.getUrl().toString());
            }

            @Override
            @SuppressWarnings("deprecation")
            public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                if (inBackup) return;   // 備用影片播放中，等下一次試播
                // 網路斷線：10 秒後重試（停住太久會自動切備用影片）
                scheduleReload(10000);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (fallback) view.evaluateJavascript(fullscreenJs(), null);
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public Bitmap getDefaultVideoPoster() {
                // 去掉部分電視上的灰色播放圖示
                return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
            }

            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                customView = view;
                root.addView(view, new FrameLayout.LayoutParams(-1, -1));
                restack();
            }

            @Override
            public void onHideCustomView() {
                if (customView != null) {
                    root.removeView(customView);
                    customView = null;
                }
            }

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                request.deny();
            }
        });
    }

    /** 只允許停留在 YouTube，點到其他連結一律擋下，不會跳走 */
    private boolean blockNavigation(String url) {
        if (!fallback) return true;   // 嵌入播放模式：完全不允許換頁
        Uri u = Uri.parse(url);
        String host = u.getHost() == null ? "" : u.getHost().toLowerCase();
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase();
        boolean ok = scheme.startsWith("http")
                && (host.equals("youtube.com") || host.endsWith(".youtube.com")
                || host.endsWith(".google.com")
                || (siteMode && (host.equals("suprememastertv.com") || host.endsWith(".suprememastertv.com"))));
        return !ok;
    }

    private void loadPlayer() {
        handler.removeCallbacks(reloadTask);
        if (userPaused) {   // 重新載入就等於繼續播放
            userPaused = false;
            handler.removeCallbacks(autoResume);
            if (pauseView != null) pauseView.setVisibility(View.GONE);
        }
        lastPlaying = SystemClock.elapsedRealtime();
        if (siteMode || embedFails >= 2) {
            loadFallback();
            return;
        }
        fallback = false;
        String html = readAsset("player.html")
                .replace("__CHANNEL__", CHANNEL_ID)
                .replace("__VID__", videoId)
                .replace("__ORIGIN__", ORIGIN)
                .replace("__MAG_ON__", "false")   // 不再開第二個播放器
                .replace("__MAG_SCALE__", String.valueOf(magScale))
                .replace("__MAG_X__", String.valueOf(magX))
                .replace("__MAG_W__", String.valueOf(magW))
                .replace("__MAG_Y__", String.valueOf(magY))
                .replace("__TRIAL__", trialLive ? "true" : "false")
                .replace("__HQ__", hq1080() ? "true" : "false");
        web.loadDataWithBaseURL(ORIGIN + "/", html, "text/html", "utf-8", null);
    }

    private void loadFallback() {
        fallback = true;
        fallbackStalls = 0;
        lastPlaying = SystemClock.elapsedRealtime();
        siteJs = null;
        web.loadUrl(siteMode ? SITE_URL : FALLBACK_URL);
    }

    private final Runnable reloadTask = new Runnable() {
        @Override
        public void run() {
            loadPlayer();
        }
    };

    private void scheduleReload(long delayMs) {
        handler.removeCallbacks(reloadTask);
        handler.postDelayed(reloadTask, delayMs);
    }

    // ---------- 看門狗：卡住、斷線、直播中斷時自動恢復 ----------

    static final String CHECK_JS =
            "(function(){var v=document.querySelector('video');"
            + "if(!v)return '0';"
            + "v.muted=false;v.volume=1;"
            + "if(v.paused){try{v.play();}catch(e){}return '0';}"
            + "return '1';})()";

    private String siteJs;

    private String siteLib() {
        if (siteJs == null) siteJs = readAsset("site.js");
        return siteJs;
    }

    private String fullscreenJs() {
        if (siteMode) return siteLib() + ";window.__ltv&&window.__ltv.full();";
        return "(function(){var s=document.getElementById('livetv-style');"
                + "if(!s){s=document.createElement('style');s.id='livetv-style';document.head.appendChild(s);}"
                + "s.textContent='video{position:fixed!important;top:0!important;left:0!important;"
                + "width:100vw!important;height:100vh!important;z-index:2147483647!important;"
                + "background:#000!important;object-fit:contain!important}"
                + "ytm-mobile-topbar-renderer,header,.mobile-topbar-header{display:none!important}';"
                + "var v=document.querySelector('video');if(v){v.muted=false;v.volume=1;}})()";
    }

    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            if (inBackup) {
                handler.postDelayed(this, CHECK_EVERY_MS);
                return;
            }
            if (userPaused) {
                lastPlaying = SystemClock.elapsedRealtime();
            } else if (!fallback) {
                if (SystemClock.elapsedRealtime() - lastPlaying > STALL_LIMIT_MS) {
                    embedFails++;
                    loadPlayer();
                }
            } else {
                web.evaluateJavascript(fullscreenJs(), null);
                web.evaluateJavascript(siteMode ? siteLib() + ";(window.__ltv?window.__ltv.check():'0')" : CHECK_JS,
                        new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String v) {
                        if ("\"1\"".equals(v)) {
                            fallbackStalls = 0;
                            lastPlaying = SystemClock.elapsedRealtime();
                        lastPlayingAt = lastPlaying;
                        } else if (++fallbackStalls >= 2 && enterBackup()) {
                            fallbackStalls = 0;
                        } else if (fallbackStalls >= 4) {
                            loadFallback();
                        }
                    }
                });
            }
            handler.postDelayed(this, CHECK_EVERY_MS);
        }
    };

    /** 網頁裡的播放器回報狀態 */
    class Bridge {
        @JavascriptInterface
        public void state(final String s) {
            handler.post(new Runnable() {
                @Override
                public void run() {
                    if ("1".equals(s)) {                 // 正在播放
                        lastPlaying = SystemClock.elapsedRealtime();
                        lastPlayingAt = lastPlaying;
                        embedFails = 0;
                        if (inBackup && trialLive) exitBackup();   // 直播恢復了
                    } else if ("0".equals(s)) {          // 直播結束
                        scheduleReload(30000);
                    }
                }
            });
        }

        /** V-21：直播畫質低於 480p 太久（字會模糊）→ 改播備用影片 */
        @JavascriptInterface
        public void lowq(final String q) {
            handler.post(new Runnable() {
                @Override
                public void run() {
                    if (inBackup || fallback) return;
                    if (enterBackup()) {
                        Toast.makeText(MainActivity.this, "網路太慢，直播畫質低於 480p，改播備用影片。\n每 3 分鐘會再試直播。",
                                Toast.LENGTH_LONG).show();
                    }
                }
            });
        }

        @JavascriptInterface
        public void error(final String code) {
            handler.post(new Runnable() {
                @Override
                public void run() {
                    if (inBackup) return;   // 試播失敗，繼續備用影片
                    // 不允許嵌入 / 播放器載入失敗 → 改用 YouTube 手機網頁
                    embedFails = 2;
                    loadFallback();
                }
            });
        }
    }

    // ---------- 遙控器 ----------

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        // 說明畫面開著時：按任意鍵（音量除外）關掉說明
        if (helpView != null && helpView.getVisibility() == View.VISIBLE
                && k != KeyEvent.KEYCODE_VOLUME_UP && k != KeyEvent.KEYCODE_VOLUME_DOWN
                && k != KeyEvent.KEYCODE_VOLUME_MUTE && k != KeyEvent.KEYCODE_POWER) {
            // V-55：左 / 右鍵切換中文 / English，其他鍵關閉
            if (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (e.getAction() == KeyEvent.ACTION_UP) {
                    helpEn = !helpEn;
                    getPreferences(MODE_PRIVATE).edit().putBoolean("helpEn", helpEn).apply();
                    showHelp(helpWhich);
                }
                return true;
            }
            if (e.getAction() == KeyEvent.ACTION_UP) hideHelp();
            return true;
        }
        // 長按確定剛叫出選單：放開的那一下不要當成「選擇」
        if (okLongFired && (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER)) {
            if (e.getAction() == KeyEvent.ACTION_UP) okLongFired = false;
            return true;
        }
        if (adjustMode != 0 && handleAdjustKey(e)) return true;
        if (menuView != null && menuView.getVisibility() == View.VISIBLE && handleMenuKey(e)) return true;
        // V-24 防誤觸：平常只有「長按確定」（或選單鍵）能叫出功能選單，其他按鍵都不起作用
        switch (k) {
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_VOLUME_MUTE:
            case KeyEvent.KEYCODE_POWER:
                return super.dispatchKeyEvent(e);   // 音量、電源照常
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                // 長按確定（約 1 秒）：功能選單；短按：只提示，不做任何事
                if (e.getAction() == KeyEvent.ACTION_DOWN && !okLongFired
                        && (e.isLongPress() || e.getRepeatCount() >= 8)) {
                    okLongFired = true;
                    showMenu();
                } else if (e.getAction() == KeyEvent.ACTION_UP) {
                    if (userPaused) togglePause();   // V-41 暫停中：短按確定 = 繼續播放
                    else lockHint();
                }
                return true;
            // V-41 暫停中：左右鍵 = 後退 / 前進（平常不起作用，避免誤觸）
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (userPaused) {
                    heldSeek(e, k == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);   // 按住會連續後退 / 前進
                } else if (e.getAction() == KeyEvent.ACTION_UP) {
                    lockHint();
                }
                return true;
            case KeyEvent.KEYCODE_MENU:
                if (e.getAction() == KeyEvent.ACTION_UP) showMenu();
                return true;
            // V-40：遙控器的「倒轉 / 快轉」鍵：後退 / 前進
            case KeyEvent.KEYCODE_MEDIA_REWIND:
            case KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD:
            case KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD:
                heldSeek(e, -1);
                return true;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
            case KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD:
            case KeyEvent.KEYCODE_MEDIA_STEP_FORWARD:
                heldSeek(e, 1);
                return true;
            // V-38：遙控器的「播放 / 暫停」鍵：按一次暫停，再按一次繼續
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
                if (e.getAction() == KeyEvent.ACTION_UP) {
                    if (k == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                            || (k == KeyEvent.KEYCODE_MEDIA_PAUSE) != userPaused) togglePause();
                }
                return true;
            default:
                if (e.getAction() == KeyEvent.ACTION_UP) lockHint();
                return true;   // 其他按鍵全部忽略
        }
    }

    static final int LOCK_HINT_MS = 15000;   // 提示顯示 15 秒
    private TextView lockHintView;

    /** 平常按到其他鍵：畫面下方顯示 15 秒「怎麼進選單」（再按會重新計時） */
    private void lockHint() {
        if (lockHintView == null) {
            lockHintView = new TextView(this);
            lockHintView.setTextColor(Color.WHITE);
            lockHintView.setBackgroundColor(Color.argb(220, 0, 60, 120));
            lockHintView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 22);
            int pad = Math.round(getResources().getDisplayMetrics().density * 12);
            lockHintView.setPadding(pad * 2, pad, pad * 2, pad);
            lockHintView.setFocusable(false);
            lockHintView.setText("要操作請長按「確定」約 1 秒，進入功能選單");
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2,
                    android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL);
            lp.bottomMargin = pad * 4;
            root.addView(lockHintView, lp);
        }
        lockHintView.setVisibility(View.VISIBLE);
        lockHintView.bringToFront();
        handler.removeCallbacks(hideLockHint);
        handler.postDelayed(hideLockHint, LOCK_HINT_MS);
    }

    private final Runnable hideLockHint = new Runnable() {
        @Override
        public void run() {
            if (lockHintView != null) lockHintView.setVisibility(View.GONE);
        }
    };

    // ---------- 功能選單（V-22）：長按確定 或 選單鍵。只用上下左右、確定、返回，任何遙控器都能操作 ----------

    /** V-25 最高畫質 1080p。沒設定過時：記憶體 1.5 GB 以上的電視（如 Sony）開，小電視（512 MB）關，免得卡 */
    private boolean hq1080() {
        android.content.SharedPreferences sp = getSharedPreferences("hq", MODE_PRIVATE);
        if (sp.contains("on")) return sp.getBoolean("on", false);
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
            android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return !am.isLowRamDevice() && mi.totalMem >= 1500L * 1024 * 1024;
        } catch (Exception e) {
            return false;
        }
    }

    private TextView menuView, adjustView;
    private int menuIdx = M_PAUSE;
    private int adjustMode = 0;          // 0 = 沒有；1 = 調位置；2 = 調大小
    private boolean okLongFired = false;
    static final int M_URL_SET = 0, M_URL_SHOW = 1, M_LANG = 2, M_PAUSE = 3, M_SEEK = 4, M_MAG = 5, M_MAG_LANG = 6,
            M_POS = 7, M_SIZE = 8, M_LEFT_CUT = 9, M_EN = 10, M_EN_LANG = 11, M_EN_TRACK = 12, M_EN_POS = 13,
            M_EN_SIZE = 14, M_BLUE = 15, M_INFO = 16, M_HQ = 17, M_HDMI = 18, M_KEYS = 19, M_INSTALL = 20,
            M_HOME = 21, M_TVHOME = 22, M_SAVE_DEF = 23, M_RESET = 24, M_CLOSE = 25, M_COUNT = 26;

    // ===== V-60：選單 / 說明可以切換英文 =====
    static final String[] MAG_LANGS_EN = {"Traditional Chinese", "Simplified Chinese", "Japanese", "Korean"};
    static final String[] EN_HINT_L_EN = {"English", "German", "French", "Spanish", "Portuguese", "Indonesian",
            "Ukrainian", "Bulgarian", "Telugu", "Punjabi", "Thai", "other", "other", "other", "other"};
    static final String[] EN_HINT_R_EN = {"Vietnamese", "Indonesian / Malay", "Hungarian", "Polish", "Romanian",
            "Italian / Czech", "Mongolian", "Russian", "Hindi", "Persian", "Arabic", "other", "other", "other", "other"};

    String enLineNameEn() {
        int col = enLine / EN_ROWS, row = enLine % EN_ROWS;
        return (col == 0 ? "left" : "right") + " column, line " + (row + 1) + " (usually "
                + (col == 0 ? EN_HINT_L_EN[row] : EN_HINT_R_EN[row]) + ")";
    }

    private static String onOff(boolean on) {
        return on ? "ON (OK = off)" : "OFF (OK = on)";
    }

    private String menuLabelEn(int i) {
        switch (i) {
            case M_LANG: return "Language: English   \u25C0 \u25B6 中文";
            case M_PAUSE: return userPaused ? "Resume (paused now)" : "Pause";
            case M_URL_SET: return "Set live URL (OK = choose from list)";
            case M_URL_SHOW: return "Show current URL" + (siteMode ? " (website mode)" : " (YouTube)");
            case M_SEEK: return "Back / forward " + SEEK_SEC + " s   \u25C0 \u25B6 (OK = jump to live)";
            case M_MAG: return "Left big subtitles: " + onOff(magOn);
            case M_MAG_LANG: return "Left column to magnify: " + MAG_LANGS_EN[magLang] + "   \u25C0 \u25B6 change";
            case M_POS: return "Adjust big subtitle position (move text)";
            case M_SIZE: return "Adjust big subtitle size (zoom, frame width)";
            case M_LEFT_CUT: return "Remove foreign text from left subtitles: " + onOff(leftCut);
            case M_EN: return "Bottom subtitle magnifier: " + onOff(enOn);
            case M_EN_LANG: return "Bottom line to magnify: " + enLineNameEn() + "   \u25C0 \u25B6 change";
            case M_EN_TRACK: return "Bottom auto-track height: " + onOff(enTrack);
            case M_EN_POS: return "Adjust bottom position (move; can pick any language)";
            case M_EN_SIZE: return "Adjust bottom range (frame height, width)";
            case M_BLUE: return "Anti-blue-light: " + bluePct() + "   \u25C0 \u25B6 adjust";
            case M_INFO: return "Show playback report (quality, network)";
            case M_HQ: return "Max quality: " + (hq1080() ? "1080p" : "720p") + " (OK = switch)";
            case M_HDMI:
                if (!HdmiWatcher.supported(this)) return "HDMI auto-switch: not supported on this TV";
                return "HDMI auto-switch: " + (HdmiWatcher.enabled(this) ? "ON" : "OFF") + " (OK = switch)";
            case M_KEYS: return "Remote control guide (Chinese / English)";
            case M_INSTALL: return "Installation guide (Chinese / English)";
            case M_HOME: return "Set as boot home screen";
            case M_TVHOME: return "Go to TV home screen (Sony / Google TV)";
            case M_SAVE_DEF:
                return SystemClock.elapsedRealtime() < saveArmedUntil
                        ? "Save current layout as defaults: press OK again to confirm"
                        : "Save current sizes / positions as the defaults";
            case M_RESET:
                return SystemClock.elapsedRealtime() < resetArmedUntil
                        ? "Restore defaults: press OK again to confirm"
                        : "Restore defaults (subtitles, anti-blue-light, quality, HDMI)";
            default: return "Close menu (or press BACK)";
        }
    }

    // V-82：可以選的網址（不用打字）。第 1 個 = YouTube 直播（預設）；其他 = 無上師官網（網頁模式，較吃資源）
    static final String[] URL_LIST = {
            DEFAULT_URL,
            "https://suprememastertv.com/webtv/",
            "https://suprememastertv.com/max/",
            "https://suprememastertv.com/ch1/max/",
            "https://suprememastertv.com/gb1/max/",
            "https://suprememastertv.com/en1/max/",
    };
    static final String[] URL_NAMES = {
            "YouTube 直播（預設，省資源，雜牌電視也能播）",
            "官網直播（webtv）",
            "官網 Max",
            "官網 Max（繁體中文頁）",
            "官網 Max（簡體中文頁）",
            "官網 Max（英文頁）",
    };
    static final String[] URL_NAMES_EN = {
            "YouTube live (default, light — works on 512MB TVs)",
            "Official website live (webtv)",
            "Official website Max",
            "Official Max (Traditional Chinese page)",
            "Official Max (Simplified Chinese page)",
            "Official Max (English page)",
    };

    /** V-82：不用打字，從清單選一個網址 */
    private void askLiveUrl() {
        String[] names = new String[URL_LIST.length];
        int cur = -1;
        for (int i = 0; i < URL_LIST.length; i++) {
            names[i] = (i + 1) + ". " + (helpEn ? URL_NAMES_EN[i] : URL_NAMES[i]) + "\n" + URL_LIST[i];
            if (URL_LIST[i].equals(liveUrl)) cur = i;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle(helpEn ? "Set live URL (UP/DOWN choose, OK select; 2-6 need a stronger TV)"
                        : "設定連接網址（上下選擇，按確定；2～6 是官網，比較吃資源，建議 Sony 用）")
                .setSingleChoiceItems(names, cur, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        d.dismiss();
                        if (!URL_LIST[which].equals(liveUrl)) setLiveUrl(URL_LIST[which]);
                        else Toast.makeText(MainActivity.this, helpEn ? "No change" : "網址沒有改變", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(helpEn ? "Cancel" : "取消", null)
                .show();
    }

    private void setLiveUrl(String url) {
        url = url == null ? "" : url.trim();
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            if (url.length() > 3 && url.contains(".")) url = "https://" + url;
            else {
                Toast.makeText(this, helpEn ? "Not a valid address" : "網址不對，沒有改", Toast.LENGTH_LONG).show();
                return;
            }
        }
        getPreferences(MODE_PRIVATE).edit().putString("liveUrl", url).apply();
        applyLiveUrl(url);
        Toast.makeText(this, (helpEn ? "Live URL set:\n" : "已設定連接網址：\n") + url, Toast.LENGTH_LONG).show();
        if (!inBackup) loadPlayer();
    }

    private void toggleUiLang() {
        helpEn = !helpEn;
        getPreferences(MODE_PRIVATE).edit().putBoolean("helpEn", helpEn).apply();
    }

    private String menuLabel(int i) {
        if (helpEn) return menuLabelEn(i);
        switch (i) {
            case M_LANG: return "介面語言：中文　◀ ▶ English";
            case M_URL_SET: return "設定連接網址（確定 = 從清單選一個）";
            case M_URL_SHOW: return "顯示目前網址" + (siteMode ? "（網頁模式）" : "（YouTube）");
            case M_PAUSE: return userPaused ? "繼續播放（目前暫停中）" : "暫停播放";
            case M_SEEK: return "後退 / 前進 " + SEEK_SEC + " 秒　◀ ▶（確定 = 回到直播最新畫面）";
            case M_MAG_LANG: return "左邊放大哪一排：" + MAG_LANGS[magLang] + "　◀ ▶ 換";
            case M_EN: return "下方外文放大：" + (enOn ? "開（確定 = 關）" : "關（確定 = 開）");
            case M_EN_LANG: return "下方放大哪一行：" + enLineName() + "　◀ ▶ 換";
            case M_LEFT_CUT: return "左邊大字幕去除外文：" + (leftCut ? "開（確定 = 關）" : "關（確定 = 開）");
            case M_EN_TRACK: return "下方自動跟蹤高低：" + (enTrack ? "開（確定 = 關）" : "關（確定 = 開）");
            case M_EN_POS: return "調整下方放大位置（上下左右移動，也可選各語系）";
            case M_EN_SIZE: return "調整下方放大範圍（框高矮、寬窄）";
            case M_MAG: return "左邊大字幕：" + (magOn ? "開（確定 = 關）" : "關（確定 = 開）");
            case M_POS: return "調整大字幕位置（上下左右移動字）";
            case M_SIZE: return "調整大字幕大小（放大縮小、框寬窄）";
            case M_BLUE: return "抗藍光比例：" + bluePct() + "　◀ ▶ 調整";
            case M_INFO: return "顯示播放情況報告（畫質、網路回報）";
            case M_HQ: return "最高畫質：" + (hq1080() ? "1080p" : "720p") + "（確定 = 切換）";
            case M_HDMI:
                if (!HdmiWatcher.supported(this)) return "HDMI 自動切換：這臺電視不支援";
                return "HDMI 自動切換：" + (HdmiWatcher.enabled(this) ? "開" : "關") + "（確定 = 切換）";
            case M_KEYS: return "遙控器操作說明（含中英切換）";
            case M_INSTALL: return "安裝說明（含中英切換）";
            case M_HOME: return "設定開機主頁";
            case M_TVHOME: return "回到電視主頁（Sony / Google TV 主頁）";
            case M_SAVE_DEF:
                return SystemClock.elapsedRealtime() < saveArmedUntil
                        ? "把目前的大小位置存成原來的設定：再按一次確定就存"
                        : "把目前的大小位置存成原來的設定";
            case M_RESET:
                return SystemClock.elapsedRealtime() < resetArmedUntil
                        ? "恢復原來的設定：再按一次確定就恢復"
                        : "恢復原來的設定（大字幕、抗藍光、畫質、HDMI）";
            default: return "關閉選單（或按返回鍵）";
        }
    }

    private void showMenu() {
        handler.removeCallbacks(hideLockHint);
        hideLockHint.run();
        if (menuView == null) {
            menuView = new TextView(this);
            menuView.setTextColor(Color.WHITE);
            menuView.setBackgroundColor(Color.argb(230, 10, 20, 40));
            // V-42：依螢幕高度縮放字級，讓全部項目一次顯示完，不會被切掉
            int lines = M_COUNT + 3;
            int padV = Math.round(getResources().getDisplayMetrics().density * 14);
            float avail = getResources().getDisplayMetrics().heightPixels * 0.94f - padV * 2;
            float px = Math.min(avail / (lines * 1.18f * 1.25f),
                    android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 22,
                            getResources().getDisplayMetrics()));
            menuView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px);
            menuView.setLineSpacing(0f, 1.18f);
            int pad = Math.round(getResources().getDisplayMetrics().density * 28);
            menuView.setPadding(pad, padV, pad, padV);
            menuView.setFocusable(false);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, android.view.Gravity.CENTER);
            root.addView(menuView, lp);
        }
        drawMenu();
        menuView.setVisibility(View.VISIBLE);
        menuView.bringToFront();
        handler.removeCallbacks(autoHideMenu);
        handler.postDelayed(autoHideMenu, 60000);
    }

    /** V-52：選單畫好後量一下，超出螢幕就把字縮小，直到整頁放得下 */
    private int menuFitTries = 0;
    private final Runnable fitMenu = new Runnable() {
        @Override
        public void run() {
            if (menuView == null || menuView.getVisibility() != View.VISIBLE) return;
            int avail = root.getHeight();
            if (avail <= 0) return;
            if (menuView.getHeight() > avail * 0.97f && menuFitTries++ < 12) {
                menuView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, menuView.getTextSize() * 0.93f);
                menuView.post(this);
            }
        }
    };

    private void drawMenu() {
        StringBuilder b = new StringBuilder();
        if (helpEn) {
            b.append("Function Menu   (UP/DOWN choose, OK select, BACK close)\n");
            b.append("Version: ").append(appVersion()).append("   Built: ").append(buildDate()).append("\n\n");
        } else {
            b.append("功能選單　（上下選擇，確定執行，返回關閉）\n");
            b.append("目前版本：").append(appVersion()).append("　改版時間：").append(buildDate()).append("\n\n");
        }
        for (int i = 0; i < M_COUNT; i++) {
            b.append(i == menuIdx ? "▶ " : "　 ").append(menuLabel(i)).append("\n");
        }
        menuView.setText(b.toString());
        menuFitTries = 0;
        menuView.post(fitMenu);
    }

    /** 目前安裝的版本，例如 V-30 */
    private String appVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    /** 改版日期（編譯當天），由 build.gradle 自動寫入 */
    private String buildDate() {
        try {
            int id = getResources().getIdentifier("build_date", "string", getPackageName());
            return id == 0 ? "?" : getString(id);
        } catch (Exception e) {
            return "?";
        }
    }

    /** 抗藍光比例：0 級 = 關閉，1～5 級 = 20%～100% */
    private String bluePct() {
        return blueLevel == 0 ? "關閉（0%）" : (blueLevel * 100 / BLUE_MAX) + "%";
    }

    private long resetArmedUntil = 0;

    // ---------- V-40 後退 / 前進 ----------
    static final int SEEK_SEC = 10;   // 每按一次跳 10 秒

    // V-54：按住快轉 / 倒轉（或暫停中的左右鍵）會一直連續跑，按越久跳越快
    private long seekHoldStart = 0, seekLast = 0;

    private void heldSeek(KeyEvent e, int dir) {
        if (e.getAction() != KeyEvent.ACTION_DOWN) return;
        long now = SystemClock.elapsedRealtime();
        if (e.getRepeatCount() == 0) {
            seekHoldStart = now;
            seekLast = now;
            seekBy(dir * SEEK_SEC);
            return;
        }
        if (now - seekLast < 300) return;          // 按住時每 0.3 秒跳一次
        seekLast = now;
        long held = now - seekHoldStart;
        int step = held < 2000 ? SEEK_SEC : (held < 5000 ? 30 : 60);
        seekBy(dir * step);
    }

    private Toast seekToast;

    private void seekBy(int sec) {
        if (inBackup || (fallback && !siteMode)) {
            Toast.makeText(this, "目前在播備用影片 / 網頁模式，不能後退或前進", Toast.LENGTH_SHORT).show();
            return;
        }
        lastPlaying = SystemClock.elapsedRealtime();
        String js = (fallback && siteMode) ? siteLib() + ";(window.__ltv?window.__ltv.seek(" + sec + "):-1)"
                : "seekBy(" + sec + ")";
        web.evaluateJavascript(js, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String v) {
                int behind;
                try {
                    behind = (int) Math.round(Double.parseDouble(v));
                } catch (Exception e) {
                    behind = -1;
                }
                String msg;
                if (behind < 0) msg = "這個直播目前不能後退或前進";
                else if (behind <= 2) msg = "已經是直播最新畫面";
                else if (behind < 60) msg = "比直播最新畫面慢 " + behind + " 秒";
                else msg = "比直播最新畫面慢 " + (behind / 60) + " 分 " + (behind % 60) + " 秒";
                if (seekToast != null) seekToast.cancel();   // 連續跳時只留最新一個提示
                seekToast = Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT);
                seekToast.show();
            }
        });
    }

    // ---------- V-38 暫停 / 繼續播放 ----------
    static final long AUTO_RESUME_MS = 30 * 60 * 1000L;   // 暫停 30 分鐘沒人管，自動繼續播放
    private TextView pauseView;

    private void togglePause() {
        if (!userPaused && (inBackup || (fallback && !siteMode))) {
            Toast.makeText(this, "目前在播備用影片 / 網頁模式，不能暫停", Toast.LENGTH_SHORT).show();
            return;
        }
        userPaused = !userPaused;
        web.evaluateJavascript((fallback && siteMode)
                ? siteLib() + ";window.__ltv&&window.__ltv.pause(" + userPaused + ")"
                : "userPause(" + userPaused + ")", null);
        lastPlaying = SystemClock.elapsedRealtime();
        handler.removeCallbacks(autoResume);
        if (userPaused) {
            if (pauseView == null) {
                pauseView = new TextView(this);
                pauseView.setTextColor(Color.WHITE);
                pauseView.setBackgroundColor(Color.argb(200, 0, 0, 0));
                pauseView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 22);
                int pad = Math.round(getResources().getDisplayMetrics().density * 12);
                pauseView.setPadding(pad * 2, pad, pad * 2, pad);
                pauseView.setFocusable(false);
                pauseView.setText("❚❚ 暫停中　◀ ▶ 後退 / 前進 " + SEEK_SEC + " 秒　｜　確定 或「播放 / 暫停」鍵 = 繼續播放\n（30 分鐘後自動繼續播放）");
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2,
                        android.view.Gravity.TOP | android.view.Gravity.CENTER_HORIZONTAL);
                lp.topMargin = pad * 2;
                root.addView(pauseView, lp);
            }
            pauseView.setVisibility(View.VISIBLE);
            pauseView.bringToFront();
            handler.postDelayed(autoResume, AUTO_RESUME_MS);
        } else {
            if (pauseView != null) pauseView.setVisibility(View.GONE);
            Toast.makeText(this, "繼續播放", Toast.LENGTH_SHORT).show();
        }
    }

    private final Runnable autoResume = new Runnable() {
        @Override
        public void run() {
            if (userPaused) togglePause();
        }
    };

    /**
     * 恢復原來的設定：大字幕開、位置大小回到預設、抗藍光關、最高畫質回到自動、HDMI 自動切換開。
     * 不會動到：播放情況報告的網址（check.txt）、開機自動播放、截圖權限、備用影片。
     */
    // ===== V-61：把目前的大小位置存成「原來的設定」 =====
    static final String[] DEF_FLOATS = {"ms3", "mx3", "mw3", "my3", "ex1", "ey1", "ew1", "eh1"};
    static final String[] DEF_INTS = {"blue", "magLang", "enLine"};
    static final String[] DEF_BOOLS = {"magOn3", "enOn1", "enTrack", "leftCut"};
    private long saveArmedUntil = 0;

    private void saveAsDefaults() {
        android.content.SharedPreferences.Editor d = getSharedPreferences("defaults", MODE_PRIVATE).edit().clear();
        d.putFloat("ms3", magScale).putFloat("mx3", magX).putFloat("mw3", magW).putFloat("my3", magY);
        d.putFloat("ex1", enX).putFloat("ey1", clamp(enY + trackDy, 0f, 0.95f)).putFloat("ew1", enW).putFloat("eh1", enH);
        d.putInt("blue", blueLevel).putInt("magLang", magLang).putInt("enLine", enLine);
        d.putBoolean("magOn3", magOn).putBoolean("enOn1", enOn).putBoolean("enTrack", enTrack).putBoolean("leftCut", leftCut);
        d.putBoolean("saved", true).apply();
        Toast.makeText(this, helpEn ? "Saved. \"Restore defaults\" will come back to this layout."
                : "已存好。以後「恢復原來的設定」就會回到現在這個樣子", Toast.LENGTH_LONG).show();
    }

    private void resetSettings() {
        getPreferences(MODE_PRIVATE).edit()
                .remove("ms3").remove("mx3").remove("mw3").remove("my3")
                .remove("magOn3").remove("blue")
                .remove("enOn1").remove("ex1").remove("ey1").remove("ew1").remove("eh1")
                .remove("magLang").remove("enLine").remove("enTrack").remove("leftCut").apply();
        // V-61：有存過「原來的設定」就用存的那一份
        android.content.SharedPreferences def = getSharedPreferences("defaults", MODE_PRIVATE);
        if (def.getBoolean("saved", false)) {
            android.content.SharedPreferences.Editor e = getPreferences(MODE_PRIVATE).edit();
            for (String k : DEF_FLOATS) if (def.contains(k)) e.putFloat(k, def.getFloat(k, 0f));
            for (String k : DEF_INTS) if (def.contains(k)) e.putInt(k, def.getInt(k, 0));
            for (String k : DEF_BOOLS) if (def.contains(k)) e.putBoolean(k, def.getBoolean(k, true));
            e.apply();
        }
        // V-61：恢復後先暫停，方便馬上調整
        getPreferences(MODE_PRIVATE).edit().putBoolean("pauseAfterReset", true).apply();
        leftCut = true;
        enTrack = true;
        trackDy = 0f;
        getSharedPreferences("hq", MODE_PRIVATE).edit().clear().apply();
        HdmiWatcher.setEnabled(this, true);
        Toast.makeText(this, "已恢復原來的設定，重新載入中…", Toast.LENGTH_LONG).show();
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                recreate();
            }
        }, 800);
    }

    private void hideMenu() {
        handler.removeCallbacks(autoHideMenu);
        if (menuView != null) menuView.setVisibility(View.GONE);
    }

    private final Runnable autoHideMenu = new Runnable() {
        @Override
        public void run() {
            hideMenu();
        }
    };

    private boolean handleMenuKey(KeyEvent e) {
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN
                || k == KeyEvent.KEYCODE_VOLUME_MUTE || k == KeyEvent.KEYCODE_POWER) return false;
        // V-42：方向鍵按下就動，按住會連續跳（長按快速移動）；其他鍵放開才執行
        boolean arrow = k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN
                || k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT;
        if (arrow ? e.getAction() != KeyEvent.ACTION_DOWN : e.getAction() != KeyEvent.ACTION_UP) return true;
        boolean held = e.getRepeatCount() > 0;
        handler.removeCallbacks(autoHideMenu);
        handler.postDelayed(autoHideMenu, 60000);
        switch (k) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (held && menuIdx == 0) break;              // 按住時到頂就停，不繞回最下面
                menuIdx = (menuIdx + M_COUNT - 1) % M_COUNT;
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (held && menuIdx == M_COUNT - 1) break;    // 按住時到底就停
                menuIdx = (menuIdx + 1) % M_COUNT;
                break;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (menuIdx == M_BLUE) changeBlue(k == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                if (menuIdx == M_LANG) { toggleUiLang(); drawMenu(); }
                if (menuIdx == M_SEEK) seekBy(k == KeyEvent.KEYCODE_DPAD_RIGHT ? SEEK_SEC : -SEEK_SEC);
                if (menuIdx == M_MAG_LANG || menuIdx == M_EN_LANG) {
                    // V-52：換語言時把選單收起來，才看得到放大的結果
                    boolean left = menuIdx == M_MAG_LANG;
                    hideMenu();
                    if (left && !magOn) toggleMag();
                    if (!left && !enOn) toggleEn();
                    startAdjust(left ? 5 : 6);
                    if (left) stepMagLang(k == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                    else stepEnLine(k == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                    return true;
                }
                break;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                menuSelect();
                return true;
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_ESCAPE:
            case KeyEvent.KEYCODE_MENU:
                hideMenu();
                return true;
            default:
                return true;
        }
        drawMenu();
        return true;
    }

    private void menuSelect() {
        switch (menuIdx) {
            case M_PAUSE:
                hideMenu();
                togglePause();
                break;
            case M_SEEK:
                seekBy(24 * 3600);   // 跳到直播最新畫面
                break;
            case M_MAG_LANG:
                hideMenu();
                if (!magOn) toggleMag();
                startAdjust(5);
                break;
            case M_EN_LANG:
                hideMenu();
                if (!enOn) toggleEn();
                startAdjust(6);
                break;
            case M_EN:
                toggleEn();
                drawMenu();
                break;
            case M_LANG:
                toggleUiLang();
                drawMenu();
                break;
            case M_URL_SHOW:
                Toast.makeText(this, (helpEn ? "Current URL:\n" : "目前網址：\n") + liveUrl
                        + (siteMode ? (helpEn ? "\n(website mode)" : "\n（網頁模式，比較吃資源）")
                        : (helpEn ? "\n(YouTube embedded player)" : "\n（YouTube 嵌入播放）")), Toast.LENGTH_LONG).show();
                break;
            case M_URL_SET:
                hideMenu();
                askLiveUrl();
                break;
            case M_LEFT_CUT:
                leftCut = !leftCut;
                getPreferences(MODE_PRIVATE).edit().putBoolean("leftCut", leftCut).apply();
                refreshMag();
                drawMenu();
                break;
            case M_EN_TRACK:
                enTrack = !enTrack;
                trackDy = 0f;
                getPreferences(MODE_PRIVATE).edit().putBoolean("enTrack", enTrack).apply();
                refreshMag();
                drawMenu();
                break;
            case M_EN_POS:
            case M_EN_SIZE:
                hideMenu();
                if (!enOn) toggleEn();
                startAdjust(menuIdx == M_EN_POS ? 3 : 4);
                break;
            case M_MAG:
                toggleMag();
                drawMenu();
                break;
            case M_POS:
            case M_SIZE:
                hideMenu();
                if (!magOn) toggleMag();
                startAdjust(menuIdx == M_POS ? 1 : 2);
                break;
            case M_BLUE:
                changeBlue(blueLevel >= BLUE_MAX ? -blueLevel : 1);   // 確定：一級一級加，到頂回到關閉
                drawMenu();
                break;
            case M_INFO:
                hideMenu();
                toggleInfo();
                break;
            case M_HQ: {
                boolean on = !hq1080();
                getSharedPreferences("hq", MODE_PRIVATE).edit().putBoolean("on", on).apply();
                Toast.makeText(this, on ? "最高畫質改為 1080p（網速夠才會到 1080p）"
                        : "最高畫質改為 720p（較省網路、較不卡）", Toast.LENGTH_LONG).show();
                drawMenu();
                if (!inBackup && !fallback) loadPlayer();   // 重新載入直播，套用新設定
                break;
            }
            case M_HDMI:
                if (HdmiWatcher.supported(this)) {
                    boolean on = !HdmiWatcher.enabled(this);
                    HdmiWatcher.setEnabled(this, on);
                    Toast.makeText(this, on ? "HDMI 自動切換：開" : "HDMI 自動切換：關", Toast.LENGTH_SHORT).show();
                }
                drawMenu();
                break;
            case M_KEYS:
                hideMenu();
                showHelp(HELP_KEYS);
                break;
            case M_INSTALL:
                hideMenu();
                showHelp(HELP_INSTALL);
                break;
            case M_HOME:
                hideMenu();
                showHomeSetupDialog();
                break;
            case M_SAVE_DEF:
                if (SystemClock.elapsedRealtime() < saveArmedUntil) {
                    saveArmedUntil = 0;
                    saveAsDefaults();
                } else {
                    saveArmedUntil = SystemClock.elapsedRealtime() + 5000;
                }
                drawMenu();
                break;
            case M_RESET:
                if (SystemClock.elapsedRealtime() < resetArmedUntil) {
                    resetArmedUntil = 0;
                    hideMenu();
                    resetSettings();
                } else {
                    resetArmedUntil = SystemClock.elapsedRealtime() + 5000;   // 5 秒內再按一次確定
                    drawMenu();
                }
                break;
            case M_TVHOME:
                hideMenu();
                exitToTvHome();
                break;
            default:
                hideMenu();
        }
    }

    /** 調大字幕：1 = 位置（上下左右移動字），2 = 大小（上下放大縮小，左右框窄寬）；確定切換，返回結束 */
    private void startAdjust(int mode) {
        adjustMode = mode;
        if (mirror != null) mirror.showEnBorder(mode == 3 || mode == 4 || mode == 6);
        if (adjustView == null) {
            adjustView = new TextView(this);
            adjustView.setTextColor(Color.WHITE);
            adjustView.setBackgroundColor(Color.argb(210, 0, 60, 120));
            adjustView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 18);
            int pad = Math.round(getResources().getDisplayMetrics().density * 10);
            adjustView.setPadding(pad * 2, pad, pad * 2, pad);
            adjustView.setFocusable(false);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2,
                    android.view.Gravity.TOP | android.view.Gravity.CENTER_HORIZONTAL);
            lp.topMargin = pad * 2;
            root.addView(adjustView, lp);
        }
        String t;
        if (helpEn) {
            if (mode == 1) t = "Position: arrows move the text   |   OK = size   |   BACK = done";
            else if (mode == 2) t = "Size: UP/DOWN zoom   LEFT/RIGHT frame width   |   OK = position   |   BACK = done";
            else if (mode == 5) t = "Left: " + MAG_LANGS_EN[magLang] + "   |   LEFT/RIGHT change   |   OK / BACK = done";
            else if (mode == 6) t = "Bottom: " + enLineNameEn() + "   |   LEFT/RIGHT change line   UP/DOWN fine-tune   |   OK / BACK = done";
            else if (mode == 3) t = "Bottom position: arrows move   |   OK = range   |   BACK = done";
            else t = "Bottom range: UP/DOWN taller / shorter   LEFT/RIGHT narrower / wider   |   OK = position   |   BACK = done";
        } else if (mode == 1) t = "調整位置：▲▼◀▶ 移動大字幕裡的字　｜　確定 = 改調大小　｜　返回 = 完成";
        else if (mode == 2) t = "調整大小：▲▼ 放大縮小　◀▶ 框變窄變寬　｜　確定 = 改調位置　｜　返回 = 完成";
        else if (mode == 5) t = "左邊放大：" + MAG_LANGS[magLang] + "　｜　◀ ▶ 換語言　｜　確定 / 返回 = 完成";
        else if (mode == 6) t = "下方放大：" + enLineName() + "　｜　◀ ▶ 換一行　▲▼ 微調高低　｜　確定 / 返回 = 完成";
        else if (mode == 3) t = "下方放大位置：▲▼◀▶ 移動，讓要看的那一行在框中間　｜　確定 = 改調範圍　｜　返回 = 完成";
        else t = "下方放大範圍：▲▼ 框變高 / 變矮　◀▶ 框變窄 / 變寬　｜　確定 = 改調位置　｜　返回 = 完成";
        adjustView.setText(t);
        // V-52：調下方放大時，提示條放畫面中間偏右，不擋到字幕和放大框
        FrameLayout.LayoutParams alp = (FrameLayout.LayoutParams) adjustView.getLayoutParams();
        int g = mode >= 3 ? (android.view.Gravity.CENTER_VERTICAL | android.view.Gravity.RIGHT)
                : (android.view.Gravity.TOP | android.view.Gravity.CENTER_HORIZONTAL);
        if (alp.gravity != g) {
            alp.gravity = g;
            alp.rightMargin = mode >= 3 ? Math.round(getResources().getDisplayMetrics().density * 16) : 0;
            adjustView.setLayoutParams(alp);
        }
        adjustView.setVisibility(View.VISIBLE);
        adjustView.bringToFront();
    }

    private void stopAdjust() {
        adjustMode = 0;
        if (mirror != null) mirror.showEnBorder(false);
        if (adjustView != null) adjustView.setVisibility(View.GONE);
        Toast.makeText(this, "設定已記住", Toast.LENGTH_SHORT).show();
    }

    private boolean handleAdjustKey(KeyEvent e) {
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN
                || k == KeyEvent.KEYCODE_VOLUME_MUTE || k == KeyEvent.KEYCODE_POWER) return false;
        boolean arrow = k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN
                || k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT;
        if (arrow ? e.getAction() != KeyEvent.ACTION_DOWN : e.getAction() != KeyEvent.ACTION_UP) return true;
        switch (k) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (adjustMode == 5) break;
                if (adjustMode == 6) { changeEn(0f, -0.004f, 0f, 0f); break; }
                if (adjustMode == 3) changeEn(0f, -0.004f, 0f, 0f);
                else if (adjustMode == 4) changeEn(0f, -0.0015f, 0f, 0.003f);   // 上下各多一點，字留在中間
                else if (adjustMode == 1) changeMagY(0.01f); else changeMag(0.1f, 0f);
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (adjustMode == 5) break;
                if (adjustMode == 6) { changeEn(0f, 0.004f, 0f, 0f); break; }
                if (adjustMode == 3) changeEn(0f, 0.004f, 0f, 0f);
                else if (adjustMode == 4) changeEn(0f, 0.0015f, 0f, -0.003f);
                else if (adjustMode == 1) changeMagY(-0.01f); else changeMag(-0.1f, 0f);
                break;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (adjustMode == 5) { stepMagLang(-1); startAdjust(5); break; }
                if (adjustMode == 6) { stepEnLine(-1); startAdjust(6); break; }
                if (adjustMode == 3) changeEn(-0.004f, 0f, 0f, 0f);
                else if (adjustMode == 4) changeEn(0f, 0f, -0.01f, 0f);
                else if (adjustMode == 1) changeMag(0f, 0.005f); else changeMagWidth(-0.002f);
                break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (adjustMode == 5) { stepMagLang(1); startAdjust(5); break; }
                if (adjustMode == 6) { stepEnLine(1); startAdjust(6); break; }
                if (adjustMode == 3) changeEn(0.004f, 0f, 0f, 0f);
                else if (adjustMode == 4) changeEn(0f, 0f, 0.01f, 0f);
                else if (adjustMode == 1) changeMag(0f, -0.005f); else changeMagWidth(0.002f);
                break;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (adjustMode >= 5) stopAdjust();
                else if (adjustMode >= 3) startAdjust(adjustMode == 3 ? 4 : 3);
                else startAdjust(adjustMode == 1 ? 2 : 1);
                break;
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_ESCAPE:
            case KeyEvent.KEYCODE_MENU:
                stopAdjust();
                break;
            default:
                break;
        }
        return true;
    }

    // ---------- 數字 5：畫面下方顯示即時畫質，每 2 秒更新，15 秒後自動關 ----------

    private TextView infoView;
    private long infoUntil = 0;

    private void toggleInfo() {
        if (infoView != null && infoView.getVisibility() == View.VISIBLE) {
            hideInfo();
            return;
        }
        if (infoView == null) {
            infoView = new TextView(this);
            infoView.setTextColor(Color.WHITE);
            infoView.setBackgroundColor(Color.argb(200, 0, 0, 0));
            infoView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 18);
            int pad = Math.round(getResources().getDisplayMetrics().density * 12);
            infoView.setPadding(pad * 2, pad, pad * 2, pad);
            infoView.setFocusable(false);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2,
                    android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL);
            lp.bottomMargin = pad * 3;
            root.addView(infoView, lp);
        }
        infoView.setVisibility(View.VISIBLE);
        infoView.bringToFront();
        infoUntil = SystemClock.elapsedRealtime() + 15000;
        handler.removeCallbacks(infoTick);
        handler.post(infoTick);
    }

    private void hideInfo() {
        handler.removeCallbacks(infoTick);
        if (infoView != null) infoView.setVisibility(View.GONE);
    }

    private final Runnable infoTick = new Runnable() {
        @Override
        public void run() {
            if (infoView == null || SystemClock.elapsedRealtime() > infoUntil) {
                hideInfo();
                return;
            }
            final String hb = "播放情況報告：" + Heartbeat.lastResult + "\n" + HdmiWatcher.statusText(MainActivity.this)
                    + "\n大字幕：放大 " + magScale + " 倍｜位置 " + Math.round(magX * 1000) / 10f
                    + "%｜框寬 " + Math.round(magW * 1000) / 10f + "%｜上下 " + Math.round(magY * 100) + "%"
                    + "\n左邊放大：" + MAG_LANGS[magLang] + "｜下方放大：" + (enOn ? enLineName() : "關")
                    + "\n下方框：左 " + pct(enX) + "｜上 " + pct(enY)
                    + "｜寬 " + pct(enW) + "｜高 " + pct(enH);
            if (inBackup) {
                infoView.setText("目前播放：備用影片（直播網路太慢或中斷，每 3 分鐘會再試）\n" + hb);
            } else if (fallback) {
                infoView.setText((siteMode ? "目前播放：網頁 " + SITE_URL + "（看不到畫質）\n"
                        : "目前播放：YouTube 網頁模式（看不到畫質）\n") + hb);
            } else {
                web.evaluateJavascript("qualityInfo()", new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String v) {
                        if (v == null || v.length() < 2 || "null".equals(v)) v = "\"目前畫質：偵測中\"";
                        try {
                            v = new org.json.JSONArray("[" + v + "]").getString(0);   // 正確解開中文和換行
                        } catch (Exception ex) {
                            v = v.substring(1, v.length() - 1).replace("\\n", "\n");
                        }
                        if (infoView != null) infoView.setText(v + "\n" + hb);
                    }
                });
            }
            handler.postDelayed(this, 2000);
        }
    };

    // ---------- 畫面上的說明（數字 0 / 9） ----------

    static final int HELP_KEYS = 0;
    static final int HELP_INSTALL = 1;
    private TextView helpView;
    private int helpWhich = HELP_KEYS;
    boolean helpEn = false;    // V-55：說明畫面用英文

    static final String HELP_KEYS_TEXT =
            "遙控器操作說明（防誤觸：平常按鍵都不起作用）\n\n"
            + "長按「確定」約 1 秒（或選單鍵）　叫出功能選單\n"
            + "「播放 / 暫停」鍵　　　　　　　　暫停，再按一次繼續播放\n"
            + "「倒轉 / 快轉」鍵　　　　　　　　後退 / 前進 10 秒，按住會連續跳\n"
            + "暫停中：左 / 右 = 後退 / 前進，確定 = 繼續播放\n\n"
            + "在功能選單裡：\n"
            + "上 / 下　　　選擇項目\n"
            + "確定　　　　執行\n"
            + "左 / 右　　　換語言、調抗藍光、後退 / 前進\n"
            + "返回　　　　關閉選單\n\n"
            + "調大字幕位置 / 大小時：上下左右調整，確定切換位置 / 大小，返回完成\n\n"
            + "選單裡有：暫停 / 繼續播放、後退 / 前進、左邊大字幕開關、左邊大字幕去除外文、下方自動跟蹤高低、選語言（左邊直排、下方哪一行）、下方外文放大、調位置、調大小、抗藍光、播放情況報告、最高畫質、\n"
            + "HDMI 自動切換、說明、設定開機主頁、回到電視主頁、恢復原來的設定\n\n"
            + "音量、電源照常使用；遙控器的「主頁」鍵也會回到電視主頁\n\n"
            + "（左 / 右鍵 = English　其他鍵關閉）";

    static final String HELP_KEYS_EN =
            "Remote Control Guide (keys are locked to prevent accidental presses)\n\n"
            + "Hold OK about 1 second (or MENU)   Open the function menu\n"
            + "PLAY / PAUSE key   Pause; press again to resume\n"
            + "REWIND / FAST-FORWARD keys   Back / forward 10 seconds; hold to keep skipping\n"
            + "While paused: LEFT / RIGHT = back / forward, OK = resume\n\n"
            + "In the function menu:\n"
            + "UP / DOWN   Choose an item\n"
            + "OK   Select\n"
            + "LEFT / RIGHT   Change language, anti-blue-light level, back / forward\n"
            + "BACK   Close the menu\n\n"
            + "When adjusting the subtitle position / size: arrows adjust, OK switches position / size, BACK finishes\n\n"
            + "Menu items: pause / resume, back / forward, left big subtitles on / off, remove foreign text from left subtitles, "
            + "choose language (left column, bottom line), bottom subtitle magnifier, auto-track height, position, size, "
            + "anti-blue-light, playback report, max quality, HDMI auto-switch, guides, set boot home, TV home screen, restore defaults\n\n"
            + "Volume and power keys work as usual; the HOME key returns to the TV home screen\n\n"
            + "(LEFT / RIGHT = 中文   any other key closes)";

    static final String HELP_INSTALL_EN =
            "Installation and Setup\n\n"
            + "1. Copy the new APK to a USB drive and open it with a file manager to install.\n"
            + "   If an older version is installed, install over it. Do NOT uninstall first.\n"
            + "2. First launch: screen capture prompt -> tick \"Don't show again\" -> \"Start now\";\n"
            + "   file access prompt -> \"Allow\".\n"
            + "3. TV Manager -> Auto-start: allow this app so it plays automatically at boot.\n"
            + "4. Backup videos: create a LiveTV folder on the USB drive or TV storage and put mp4 files in it;\n"
            + "   they play automatically when the network is down.\n"
            + "5. Playback report: put check.txt (one hc-ping.com URL) in the LiveTV folder\n"
            + "   or Android/data/com.example.livetv/files. Hold OK -> menu -> \"Show playback report\" to check.\n"
            + "6. Warning: never press System Reset, or SHIPPING INIT / BOARD INIT in the factory menu.\n\n"
            + "See the \"Installation and Operation Guide\" PDF for full details.\n"
            + "(LEFT / RIGHT = 中文   any other key closes)";

    static final String HELP_INSTALL_TEXT =
            "安裝與設定說明\n\n"
            + "1. 新版 APK 複製到隨身碟，用檔案管理器點它安裝。\n"
            + "　 已裝舊版：直接覆蓋安裝，不要先解除安裝。\n"
            + "2. 第一次開啟：擷取畫面詢問 → 勾「不要再顯示」→「立即開始」；\n"
            + "　 存取檔案詢問 → 按「允許」。\n"
            + "3. 電視管家 → 自啟動管理：允許「無上師電視台」，開機就會自動播放。\n"
            + "4. 備用影片：隨身碟或電視內部建 LiveTV 資料夾，放 mp4，斷網時自動播放。\n"
            + "5. 播放情況報告：check.txt（一行 hc-ping.com 網址）放 LiveTV 資料夾，\n"
            + "　 或 Android/data/com.example.livetv/files。長按確定 → 功能選單 →「顯示播放情況報告」檢視狀態。\n"
            + "6. 注意：不要按「系統復位」、工廠選單的 SHIPPING INIT / BOARD INIT。\n\n"
            + "完整說明請看「安裝與操作說明」PDF。\n"
            + "（左 / 右鍵 = English　其他鍵關閉）";

    private final Runnable autoHideHelp = new Runnable() {
        @Override
        public void run() {
            hideHelp();
        }
    };

    private void showHelp(int which) {
        if (helpView == null) {
            helpView = new TextView(this);
            helpView.setTextColor(Color.WHITE);
            helpView.setBackgroundColor(Color.argb(225, 10, 20, 40));
            helpView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 22);
            helpView.setLineSpacing(0f, 1.2f);
            int pad = Math.round(getResources().getDisplayMetrics().density * 32);
            helpView.setPadding(pad, pad, pad, pad);
            helpView.setGravity(android.view.Gravity.CENTER_VERTICAL);
            helpView.setFocusable(false);
            root.addView(helpView, new FrameLayout.LayoutParams(-1, -1));
        }
        helpWhich = which;
        helpView.setText(which == HELP_INSTALL ? (helpEn ? HELP_INSTALL_EN : HELP_INSTALL_TEXT)
                : (helpEn ? HELP_KEYS_EN : HELP_KEYS_TEXT));
        helpView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 22);
        helpView.setVisibility(View.VISIBLE);
        helpView.bringToFront();
        helpFitTries = 0;
        helpView.post(fitHelp);
        handler.removeCallbacks(autoHideHelp);
        handler.postDelayed(autoHideHelp, 60000);   // 一分鐘沒按鍵自動關掉
    }

    /** V-60：說明畫面放不下就把字縮小，整頁一次看完 */
    private int helpFitTries = 0;
    private final Runnable fitHelp = new Runnable() {
        @Override
        public void run() {
            if (helpView == null || helpView.getVisibility() != View.VISIBLE) return;
            android.text.Layout l = helpView.getLayout();
            int h = helpView.getHeight();
            if (l == null || h <= 0) {
                if (helpFitTries++ < 12) helpView.post(this);
                return;
            }
            int need = l.getHeight() + helpView.getPaddingTop() + helpView.getPaddingBottom();
            if (need > h && helpFitTries++ < 20) {
                helpView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, helpView.getTextSize() * 0.92f);
                helpView.post(this);
            }
        }
    };

    private void hideHelp() {
        handler.removeCallbacks(autoHideHelp);
        if (helpView != null) helpView.setVisibility(View.GONE);
    }

    // ---------- 抗藍光 ----------

    static final int BLUE_MAX = 5;
    /** 每一級的琥珀色濾鏡濃度（0 = 關閉） */
    static final int[] BLUE_ALPHA = {0, 26, 46, 66, 88, 110};
    private View blueFilter;
    private int blueLevel = 0;

    private void applyBlue() {
        if (blueFilter == null) return;
        if (blueLevel <= 0) {
            blueFilter.setVisibility(View.GONE);
        } else {
            blueFilter.setBackgroundColor(Color.argb(BLUE_ALPHA[blueLevel], 255, 140, 0));
            blueFilter.setVisibility(View.VISIBLE);
        }
        restack();
    }

    /** 疊放順序：直播 / 備用影片 → 抗藍光濾鏡 → 大字幕框 */
    private void restack() {
        if (blueFilter != null) blueFilter.bringToFront();
        if (mirror != null) {
            mirror.view().bringToFront();
            mirror.enView().bringToFront();
            mirror.enBorder().bringToFront();
        }
        if (helpView != null) helpView.bringToFront();
        if (menuView != null) menuView.bringToFront();
        root.requestLayout();
        root.invalidate();
    }

    private void changeBlue(int d) {
        blueLevel = Math.max(0, Math.min(BLUE_MAX, blueLevel + d));
        getPreferences(MODE_PRIVATE).edit().putInt("blue", blueLevel).apply();
        applyBlue();
        Toast.makeText(this, "抗藍光比例：" + bluePct(), Toast.LENGTH_SHORT).show();
    }

    /**
     * 截圖放大模式：放大框在最左邊，如果框的右邊蓋到原本的繁體字幕，
     * 框會截到自己，字就會消失或重複。這裡檢查會不會蓋到。
     */
    private boolean panelCoversSource(float s, float x, float w) {
        if (!useMirror()) return false;
        return w * s > x - 0.003f;
    }

    /** 舊設定若已經蓋住原本的字幕（字會消失），自動縮小到剛好不蓋到 */
    private void autoFit() {
        if (!panelCoversSource(magScale, magX, magW)) return;
        float room = magX - 0.003f;
        if (room < 0.01f) {   // 字幕位置太靠左，框再窄也放不下：把位置往右調
            magX = 0.02f;
            room = magX - 0.003f;
        }
        float s = (float) Math.floor(room / magW * 10f) / 10f;
        if (s < 1.0f) {
            s = 1.0f;
            magW = Math.max(0.01f, (float) Math.floor(room * 1000f) / 1000f);
        }
        magScale = s;
        getPreferences(MODE_PRIVATE).edit().putFloat("ms3", magScale)
                .putFloat("mx3", magX).putFloat("mw3", magW).apply();
    }

    private void tooBigToast() {
        Toast.makeText(this, "再調會蓋住原本的字幕（字會消失），已到極限。\n要更大請先在「調整大小」按左鍵把框調窄",
                Toast.LENGTH_LONG).show();
    }

    /** 上下鍵調整字幕放大倍數（1.0～3.0），左右鍵微調對準位置 */
    private void changeMag(float dScale, float dX) {
        if (!magOn) return;
        magScale = Math.round((magScale + dScale) * 10f) / 10f;
        if (magScale < 1.0f) magScale = 1.0f;
        if (magScale > 3.0f) magScale = 3.0f;
        magX = Math.round((magX + dX) * 1000f) / 1000f;
        if (magX < 0f) magX = 0f;
        if (magX > 0.3f) magX = 0.3f;
        if (panelCoversSource(magScale, magX, magW) && (dScale > 0 || dX < 0)) {
            magScale = Math.round((magScale - dScale) * 10f) / 10f;
            magX = Math.round((magX - dX) * 1000f) / 1000f;
            tooBigToast();
            return;
        }
        getPreferences(MODE_PRIVATE).edit()
                .putFloat("ms3", magScale).putFloat("mx3", magX).apply();
        refreshMag();
        Toast.makeText(this, "字幕放大 " + magScale + " 倍　位置 " + Math.round(magX * 1000) / 10f + "%",
                Toast.LENGTH_SHORT).show();
    }

    /** 調整放大框的寬度 */
    private void changeMagWidth(float d) {
        if (!magOn) return;
        magW = Math.round((magW + d) * 1000f) / 1000f;
        if (magW < 0.01f) magW = 0.01f;
        if (magW > 0.15f) magW = 0.15f;
        if (d > 0 && panelCoversSource(magScale, magX, magW)) {
            magW = Math.round((magW - d) * 1000f) / 1000f;
            tooBigToast();
            return;
        }
        getPreferences(MODE_PRIVATE).edit().putFloat("mw3", magW).apply();
        refreshMag();
        Toast.makeText(this, "框寬度 " + Math.round(magW * 1000) / 10f + "%", Toast.LENGTH_SHORT).show();
    }

    /** 調整放大框裡的字上下位置 */
    private void changeMagY(float d) {
        if (!magOn) return;
        magY = Math.round((magY + d) * 100f) / 100f;
        if (magY < 0f) magY = 0f;
        if (magY > 0.4f) magY = 0.4f;
        getPreferences(MODE_PRIVATE).edit().putFloat("my3", magY).apply();
        refreshMag();
        Toast.makeText(this, "上下位置 " + Math.round(magY * 100) + "%", Toast.LENGTH_SHORT).show();
    }

    // ---------- V-50 下方英文字幕放大 ----------

    private void toggleEn() {
        enOn = !enOn;
        getPreferences(MODE_PRIVATE).edit().putBoolean("enOn1", enOn).apply();
        Toast.makeText(this, enOn ? "下方外文放大：開" : "下方外文放大：關", Toast.LENGTH_SHORT).show();
        if (!enOn && mirror != null) mirror.hideEn();
        // V-58：下方外文放大可以單獨開關，不用先開左邊大字幕
        if (!capOn()) {
            stopCapture();
            return;
        }
        if (enOn && !mirror.isRunning()) {
            mirrorDenied = false;
            startMirrorIfNeeded();
        }
        refreshMag();
        if (enOn && mirror != null && mirror.enFailed) {
            Toast.makeText(this, "這台電視不能同時放大兩個地方，下方放大無法使用", Toast.LENGTH_LONG).show();
        }
    }

    /** dx, dy = 移動擷取位置；dw, dh = 擷取範圍變寬 / 變高 */
    private void changeEn(float dx, float dy, float dw, float dh) {
        enX = clamp(Math.round((enX + dx) * 1000f) / 1000f, 0f, 0.9f);
        enY = clamp(Math.round((enY + trackDy + dy) * 1000f) / 1000f, 0f, 0.95f);
        trackDy = 0f;
        enW = clamp(Math.round((enW + dw) * 1000f) / 1000f, 0.05f, 0.9f);
        enH = clamp(Math.round((enH + dh) * 1000f) / 1000f, 0.015f, 0.2f);
        getPreferences(MODE_PRIVATE).edit().putFloat("ex1", enX).putFloat("ey1", enY)
                .putFloat("ew1", enW).putFloat("eh1", enH).apply();
        refreshMag();
        Toast.makeText(this, "下方框：左 " + pct(enX) + "　上 " + pct(enY) + "　寬 " + pct(enW) + "　高 " + pct(enH),
                Toast.LENGTH_SHORT).show();
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static String pct(float v) {
        return Math.round(v * 1000) / 10f + "%";
    }

    /** 確定鍵：開 / 關左邊的字幕放大鏡 */
    private void toggleMag() {
        magOn = !magOn;
        if (magOn) mirrorDenied = false;   // 重新開啟時，再問一次截圖權限
        getPreferences(MODE_PRIVATE).edit().putBoolean("magOn3", magOn).apply();
        Toast.makeText(this, magOn ? "左邊大字幕：開" : "左邊大字幕：關", Toast.LENGTH_SHORT).show();
        // V-58：左邊大字幕和下方外文放大分開；兩個都關才停止擷取畫面
        if (!magOn && enOn && mirror.isRunning()) {
            mirror.hideLeft(web);
            refreshMag();
            return;
        }
        if (!capOn()) stopCapture();
        loadPlayer();
        startMirrorIfNeeded();
    }

    /** 左邊大字幕或下方外文放大，有一個開著就要擷取畫面 */
    private boolean capOn() {
        return magOn || enOn;
    }

    private void stopCapture() {
        mirror.stop();
        mirror.hide(web);
        stopService(new Intent(this, CaptureService.class));
    }

    private boolean useMirror() {
        return mirrorMode && !mirrorDenied;
    }

    /** 依目前設定重新排版放大框 */
    private void refreshMag() {
        if (!capOn() || inBackup) return;
        if (useMirror()) {
            if (magOn) autoFit();
            if (mirror.isRunning()) {
                if (magOn) mirror.layout(web, magScale, magX, magW, magY);
                else mirror.hideLeft(web);
                if (enOn) mirror.layoutEn(enX, clamp(enY + trackDy, 0f, 0.97f), enW, enH);
                else mirror.hideEn();
                if (!leftCut) mirror.setLeftBottom(-1f);
                boolean wantTrack = (enOn && enTrack) || (leftCut && magOn);
                if (wantTrack && !mirror.isTracking()) mirror.startTrack(lineListener);
                if (!wantTrack && mirror.isTracking()) mirror.stopTrack();
                restack();
            }
        } else if (!fallback && magOn) {
            web.evaluateJavascript("layout(" + magScale + "," + magX + "," + magW + "," + magY + ")", null);
        }
    }

    private void startMirrorIfNeeded() {
        if (!capOn() || !useMirror()) {
            mirror.hide(web);
            askStorageOnce();
            return;
        }
        if (mirror.isRunning()) {
            refreshMag();
            return;
        }
        if (requestingCapture) return;   // 已經在等授權了
        try {
            requestingCapture = true;
            if (android.os.Build.VERSION.SDK_INT < 34) CaptureService.start(this);   // Android 10～13：先開好
            startActivityForResult(mirror.captureIntent(), REQ_CAPTURE);
        } catch (Exception e) {
            requestingCapture = false;
            mirrorDenied = true;
            loadPlayer();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, final Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_CAPTURE) return;
        requestingCapture = false;
        askStorageOnce();
        if (resultCode != RESULT_OK || data == null) {
            captureFailed();
            return;
        }
        final int rc = resultCode;
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            // Android 10 以上：等「擷取畫面」前臺服務準備好再開始
            CaptureService.start(this);
            handler.postDelayed(new Runnable() {
                int tries = 0;
                @Override
                public void run() {
                    if (mirror.start(rc, data)) {
                        refreshMag();
                    } else if (++tries < 5) {
                        handler.postDelayed(this, 600);
                    } else {
                        captureFailed();
                    }
                }
            }, 600);
        } else if (mirror.start(rc, data)) {
            refreshMag();
        } else {
            captureFailed();
        }
    }

    private void captureFailed() {
        mirrorDenied = true;
        mirror.hide(web);
        Toast.makeText(this, "沒有允許擷取畫面，暫時不顯示大字幕。\n長按確定 → 功能選單 → 大字幕關再開，可以再問一次。",
                Toast.LENGTH_LONG).show();
    }

    // ---------- 備用影片 ----------

    /** 每 5 秒檢查：直播停住太久就切到備用影片 */
    private final Runnable stallCheck = new Runnable() {
        @Override
        public void run() {
            if (userPaused) lastPlaying = SystemClock.elapsedRealtime();   // 暫停中不算卡住
            if (!inBackup && !fallback
                    && SystemClock.elapsedRealtime() - lastPlaying > STALL_TO_BACKUP_MS) {
                enterBackup();
            }
            handler.postDelayed(this, 5000);
        }
    };

    /** 切到備用影片；找不到影片就回傳 false */
    private boolean enterBackup() {
        if (inBackup) return true;
        if (backup.refresh() == 0) {
            if (!warnedNoBackup) {
                warnedNoBackup = true;
                Toast.makeText(this, "直播停住了，但隨身碟裡找不到「LiveTV」資料夾的備用影片", Toast.LENGTH_LONG).show();
            }
            return false;
        }
        inBackup = true;
        nowBackup = true;
        trialLive = false;
        handler.removeCallbacks(reloadTask);
        web.loadUrl("about:blank");
        mirror.hide(web);           // 備用影片不需要大字幕框
        backup.start();
        Toast.makeText(this, "直播訊號不穩，改播備用影片", Toast.LENGTH_LONG).show();
        handler.removeCallbacks(tryLive);
        handler.postDelayed(tryLive, RETRY_LIVE_EVERY_MS);
        return true;
    }

    /** 在備用影片後面偷偷（靜音）試播直播 */
    private final Runnable tryLive = new Runnable() {
        @Override
        public void run() {
            if (!inBackup) return;
            if (siteMode) {   // 官網模式不能偷偷試播：直接回到直播，還是不行會再切備用影片
                inBackup = false;
                nowBackup = false;
                trialLive = false;
                backup.stop();
                loadPlayer();
                startMirrorIfNeeded();
                refreshMag();
                return;
            }
            trialLive = true;
            embedFails = 0;
            fallback = false;
            loadPlayer();
            handler.removeCallbacks(trialTimeout);
            handler.postDelayed(trialTimeout, TRIAL_TIMEOUT_MS);
        }
    };

    private final Runnable trialTimeout = new Runnable() {
        @Override
        public void run() {
            if (!inBackup || !trialLive) return;
            trialLive = false;
            web.loadUrl("about:blank");
            handler.postDelayed(tryLive, RETRY_LIVE_EVERY_MS);
        }
    };

    /** 直播恢復：關掉備用影片，開啟聲音，恢復大字幕 */
    private void exitBackup() {
        inBackup = false;
        nowBackup = false;
        trialLive = false;
        handler.removeCallbacks(tryLive);
        handler.removeCallbacks(trialTimeout);
        backup.stop();
        web.evaluateJavascript("goLive()", null);
        lastPlaying = SystemClock.elapsedRealtime();
        Toast.makeText(this, "直播恢復了", Toast.LENGTH_SHORT).show();
        startMirrorIfNeeded();
        refreshMag();
    }

    /** 第一次使用時，要讀隨身碟影片的權限（只問一次） */
    private void askStorageOnce() {
        if (askedPerm || android.os.Build.VERSION.SDK_INT < 23) return;
        askedPerm = true;
        if (checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                == android.content.pm.PackageManager.PERMISSION_GRANTED) return;
        requestingPerm = true;
        requestPermissions(new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE,
                android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, 88);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        requestingPerm = false;
    }

    /** 返回鍵連按兩次（2 秒內）：退出，回到電視原本的主頁 */
    private void onBackTap() {
        long now = SystemClock.elapsedRealtime();
        if (now - firstBackTap < 2000) {
            firstBackTap = 0;
            exitToTvHome();
        } else {
            firstBackTap = now;
            Toast.makeText(this, "再按一次返回鍵，回到電視主頁", Toast.LENGTH_SHORT).show();
        }
    }

    /** 退出到電視原本的主頁，並暫停「自動拉回」，直到下次開機或待機喚醒 */
    private void exitToTvHome() {
        userExited = true;
        Intent h = new Intent(Intent.ACTION_MAIN);
        h.addCategory(Intent.CATEGORY_HOME);
        java.util.List<android.content.pm.ResolveInfo> list = getPackageManager()
                .queryIntentActivities(h, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
        for (android.content.pm.ResolveInfo r : list) {
            if (!getPackageName().equals(r.activityInfo.packageName)) {
                h.setClassName(r.activityInfo.packageName, r.activityInfo.name);
                break;
            }
        }
        h.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(h);
        } catch (Exception ignored) {
        }
        finish();
    }

    // ---------- 工具 ----------

    private void hideSystemBars() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    private String readAsset(String name) {
        try {
            InputStream in = getAssets().open(name);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            return out.toString("UTF-8");
        } catch (Exception e) {
            return "";
        }
    }
}
