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

    // ===================== 设置区 =====================
    /** 无上师电视台 YouTube 直播频道 (Live SupremeMasterTV) */
    static final String CHANNEL_ID = "UC2dULJJ_G6TTNjsunSxP7ag";

    /** 左边「放大镜」：只把最左边那行繁体中文字幕放大，直播画面本身大小不变。
     *  遥控器：上/下 = 字幕大小，左/右 = 对准字幕位置，确定 = 开/关放大镜。会自动记住。 */
    static final float DEFAULT_MAG_SCALE = 1.8f;   // 放大倍数
    static final float DEFAULT_MAG_W = 0.034f;     // 框的宽度：只框住繁体那一行
    static final float DEFAULT_MAG_Y = 0.04f;      // 往上裁掉多少（越小，字越往下）
    static final float DEFAULT_MAG_X = 0.08f;      // 繁体字幕在画面左边的位置（画面宽度的比例）
    // =================================================

    static final String ORIGIN = "https://livetv.local";
    static final String FALLBACK_URL = "https://m.youtube.com/watch?v=ZzWBpGwKoaI";

    static final long CHECK_EVERY_MS = 30000;   // 每 30 秒检查一次
    static final long STALL_LIMIT_MS = 90000;   // 超过 90 秒没在播放就重新载入

    private final Handler handler = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private WebView web;
    private View customView;

    private boolean fallback = false;   // true = 改用 YouTube 手机网页播放
    private int embedFails = 0;
    private int fallbackStalls = 0;
    private long lastPlaying;

    private float magScale;
    private float magX;
    private float magW;
    private float magY;

    // ---------- 截图放大镜（参考 V10.exe） ----------
    static final int REQ_CAPTURE = 77;
    private ScreenMirror mirror;
    private boolean mirrorMode;          // true = 截图放大（同步），false = 双播放器
    private boolean mirrorDenied = false; // 这次没被允许截图，就暂时改用双播放器
    private boolean requestingCapture = false;

    // ---------- 备用影片：直播讯号太弱时改播 U 盘影片 ----------
    static final long STALL_TO_BACKUP_MS = 25000;     // 直播停住超过 25 秒就切备用影片
    static final long RETRY_LIVE_EVERY_MS = 180000;   // 每 3 分钟试一次直播
    static final long TRIAL_TIMEOUT_MS = 90000;       // 试播 90 秒还不到 480p 就继续备用影片
    private BackupPlayer backup;
    private boolean inBackup = false;
    private boolean trialLive = false;                // 正在背景偷偷试播直播（静音）
    private boolean warnedNoBackup = false;
    private boolean requestingPerm = false;
    private boolean askedPerm = false;
    private boolean magOn;

    private boolean askedHome = false;

    /** 播放画面是否正显示在最前面（给背景服务判断用） */
    static volatile boolean visible = false;
    static volatile boolean nowBackup = false;      // 心跳报告用：是否在播备用影片
    static volatile long lastPlayingAt = 0;         // 心跳报告用：最后一次回报正在播放的时间

    /** 使用者用返回键主动退出了（暂停自动拉回） */
    static volatile boolean userExited = false;

    private int backTaps = 0;
    private long firstBackTap = 0;

    // ---------- 生命周期 ----------

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_FULLSCREEN);

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        web.setFocusable(false);   // 遥控器方向键不会点到网页上的东西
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
        mirrorMode = true;   // V-18：取消双播放器（太耗资源），只用截图放大
        magOn = getPreferences(MODE_PRIVATE).getBoolean("magOn3", true);   // 预设：一开始就有大字幕
        setupWebView();
        showWebViewVersion();
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                showAutoStartStatus();
            }
        }, 4000);
    }

    /** 开启时在画面下方显示 WebView 版本，方便排查问题 */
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
        hideSystemBars();
        web.onResume();
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                askToBeHome();
            }
        }, 8000);
    }

    /** 本 App 是不是电视的「主页」 */
    private boolean isDefaultHome() {
        Intent h = new Intent(Intent.ACTION_MAIN);
        h.addCategory(Intent.CATEGORY_HOME);
        android.content.pm.ResolveInfo r = getPackageManager()
                .resolveActivity(h, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
        return r != null && r.activityInfo != null && getPackageName().equals(r.activityInfo.packageName);
    }

    /** 开机自动播放还没设好的话，询问要不要设为开机主页 */
    private void askToBeHome() {
        if (askedHome || isFinishing() || isDefaultHome() || AutoStartService.isEnabled(this)) return;
        // 已经能开机自动播放（收过开机或 U 盘通知），或按过「不要再显示」，就不再自动跳出
        android.content.SharedPreferences b = getSharedPreferences("boot", MODE_PRIVATE);
        if (b.getLong("bootAt", 0) > 0 || b.getLong("mountAt", 0) > 0
                || getPreferences(MODE_PRIVATE).getBoolean("noHomeAsk", false)) return;
        askedHome = true;
        showHomeSetupDialog();
    }

    /** 设为开机主页的说明窗口（遥控器选单键也会叫出来） */
    private void showHomeSetupDialog() {
        if (isFinishing()) return;
        if (isDefaultHome()) {
            Toast.makeText(this, "已经是开机主页了，通电就会自动播放", Toast.LENGTH_LONG).show();
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("设为开机主页")
                .setMessage("要让电视一通电就直接播放，把「无上师电视台」设为主页。\n\n"
                        + "按「去设定」后：\n"
                        + "．如果跳出「选择主页」，选「无上师电视台」，有「一律」就选「一律」。\n"
                        + "．如果进到设定画面，找「主页 / 桌面 / Home」，改成「无上师电视台」。\n\n"
                        + "另一个方法：直接按遥控器的主页键（房子图案），若跳出「选择主页」，选「无上师电视台」和「一律」。\n\n"
                        + "（随时可按遥控器选单键，或数字 7，再叫出这个窗口）")
                .setPositiveButton("去设定", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        openHomeSettings();
                    }
                })
                .setNegativeButton("不要再显示", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        getPreferences(MODE_PRIVATE).edit().putBoolean("noHomeAsk", true).apply();
                    }
                })
                .setNeutralButton("以后再说", null)
                .show();
    }

    /** 开启时显示开机自动播放的状态，方便排查 */
    private void showAutoStartStatus() {
        android.content.SharedPreferences p = getSharedPreferences("boot", MODE_PRIVATE);
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("MM/dd HH:mm", java.util.Locale.US);
        long boot = p.getLong("bootAt", 0), acc = p.getLong("accAt", 0), mnt = p.getLong("mountAt", 0);
        String msg = "开机通知：" + (boot > 0 ? f.format(new java.util.Date(boot)) : "从未收到")
                + "\nU盘通知：" + (mnt > 0 ? f.format(new java.util.Date(mnt)) : "从未收到")
                + "\n辅助功能：" + (AutoStartService.isEnabled(this) ? "已打开" : "未打开")
                + (acc > 0 ? "（上次 " + f.format(new java.util.Date(acc)) + "）" : "");
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }

    private void openHomeSettings() {
        // 1. 系统的「主页 App」设定画面（大多数 Android 有）
        try {
            Intent i = new Intent(Settings.ACTION_HOME_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            return;
        } catch (Exception ignored) {
        }
        // 2. 直接叫出「选择主页」清单
        try {
            Intent h = new Intent(Intent.ACTION_MAIN);
            h.addCategory(Intent.CATEGORY_HOME);
            Intent chooser = Intent.createChooser(h, "选择主页");
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(chooser);
            return;
        } catch (Exception ignored) {
        }
        // 3. 退而求其次：打开系统设定，让使用者自己找
        try {
            startActivity(new Intent(Settings.ACTION_SETTINGS));
            Toast.makeText(this, "请在设定里找「主页 / 桌面 / Home」，改成「无上师电视台」", Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "这台电视找不到主页设定，可能要用电脑设定", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onPause() {
        if (!requestingCapture && !requestingPerm) visible = false;   // 授权窗口出现时，不算离开
        super.onPause();
    }

    @Override
    protected void onStop() {
        // 离开画面（例如进入设置）时停止播放，回来时重新载入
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
        s.setMediaPlaybackRequiresUserGesture(false);   // 允许有声自动播放
        s.setSupportMultipleWindows(false);             // 不开新窗口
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
                if (inBackup) return;   // 备用影片播放中，等下一次试播
                // 网络断线：10 秒后重试（停住太久会自动切备用影片）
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
                // 去掉部分电视上的灰色播放图标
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

    /** 只允许停留在 YouTube，点到其他链接一律挡下，不会跳走 */
    private boolean blockNavigation(String url) {
        if (!fallback) return true;   // 嵌入播放模式：完全不允许换页
        Uri u = Uri.parse(url);
        String host = u.getHost() == null ? "" : u.getHost().toLowerCase();
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase();
        boolean ok = scheme.startsWith("http")
                && (host.equals("youtube.com") || host.endsWith(".youtube.com")
                || host.endsWith(".google.com"));
        return !ok;
    }

    private void loadPlayer() {
        handler.removeCallbacks(reloadTask);
        lastPlaying = SystemClock.elapsedRealtime();
        if (embedFails >= 2) {
            loadFallback();
            return;
        }
        fallback = false;
        String html = readAsset("player.html")
                .replace("__CHANNEL__", CHANNEL_ID)
                .replace("__ORIGIN__", ORIGIN)
                .replace("__MAG_ON__", "false")   // 不再开第二个播放器
                .replace("__MAG_SCALE__", String.valueOf(magScale))
                .replace("__MAG_X__", String.valueOf(magX))
                .replace("__MAG_W__", String.valueOf(magW))
                .replace("__MAG_Y__", String.valueOf(magY))
                .replace("__TRIAL__", trialLive ? "true" : "false");
        web.loadDataWithBaseURL(ORIGIN + "/", html, "text/html", "utf-8", null);
    }

    private void loadFallback() {
        fallback = true;
        fallbackStalls = 0;
        lastPlaying = SystemClock.elapsedRealtime();
        web.loadUrl(FALLBACK_URL);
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

    // ---------- 看门狗：卡住、断线、直播中断时自动恢复 ----------

    static final String CHECK_JS =
            "(function(){var v=document.querySelector('video');"
            + "if(!v)return '0';"
            + "v.muted=false;v.volume=1;"
            + "if(v.paused){try{v.play();}catch(e){}return '0';}"
            + "return '1';})()";

    private String fullscreenJs() {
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
            if (!fallback) {
                if (SystemClock.elapsedRealtime() - lastPlaying > STALL_LIMIT_MS) {
                    embedFails++;
                    loadPlayer();
                }
            } else {
                web.evaluateJavascript(fullscreenJs(), null);
                web.evaluateJavascript(CHECK_JS, new ValueCallback<String>() {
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

    /** 网页里的播放器回报状态 */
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
                        if (inBackup && trialLive) exitBackup();   // 直播恢复了
                    } else if ("0".equals(s)) {          // 直播结束
                        scheduleReload(30000);
                    }
                }
            });
        }

        /** V-21：直播画质低于 480p 太久（字会模糊）→ 改播备用影片 */
        @JavascriptInterface
        public void lowq(final String q) {
            handler.post(new Runnable() {
                @Override
                public void run() {
                    if (inBackup || fallback) return;
                    if (enterBackup()) {
                        Toast.makeText(MainActivity.this, "网络太慢，直播画质低于 480p，改播备用影片。\n每 3 分钟会再试直播。",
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
                    if (inBackup) return;   // 试播失败，继续备用影片
                    // 不允许嵌入 / 播放器载入失败 → 改用 YouTube 手机网页
                    embedFails = 2;
                    loadFallback();
                }
            });
        }
    }

    // ---------- 遥控器 ----------

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        // 说明画面开着时：按任意键（音量除外）关掉说明
        if (helpView != null && helpView.getVisibility() == View.VISIBLE
                && k != KeyEvent.KEYCODE_VOLUME_UP && k != KeyEvent.KEYCODE_VOLUME_DOWN
                && k != KeyEvent.KEYCODE_VOLUME_MUTE && k != KeyEvent.KEYCODE_POWER) {
            if (e.getAction() == KeyEvent.ACTION_UP) hideHelp();
            return true;
        }
        switch (k) {
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_VOLUME_MUTE:
            case KeyEvent.KEYCODE_POWER:
                return super.dispatchKeyEvent(e);   // 音量、电源照常
            case KeyEvent.KEYCODE_DPAD_UP:
                if (e.getAction() == KeyEvent.ACTION_UP) changeMag(0.1f, 0f);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (e.getAction() == KeyEvent.ACTION_UP) changeMag(-0.1f, 0f);
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (e.getAction() == KeyEvent.ACTION_UP) changeMag(0f, 0.005f);   // 字往左移
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (e.getAction() == KeyEvent.ACTION_UP) changeMag(0f, -0.005f);  // 字往右移
                return true;
            // 换台键（或数字 1 / 3）：框变窄 / 变宽
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
            case KeyEvent.KEYCODE_PAGE_DOWN:
            case KeyEvent.KEYCODE_1:
                if (e.getAction() == KeyEvent.ACTION_UP) changeMagWidth(-0.002f);
                return true;
            case KeyEvent.KEYCODE_CHANNEL_UP:
            case KeyEvent.KEYCODE_PAGE_UP:
            case KeyEvent.KEYCODE_3:
                if (e.getAction() == KeyEvent.ACTION_UP) changeMagWidth(0.002f);
                return true;
            // 数字 9：安装说明
            case KeyEvent.KEYCODE_9:
                if (e.getAction() == KeyEvent.ACTION_UP) showHelp(HELP_INSTALL);
                return true;
            // 数字 0：遥控器操作说明
            case KeyEvent.KEYCODE_0:
                if (e.getAction() == KeyEvent.ACTION_UP) showHelp(HELP_KEYS);
                return true;
            // 数字 5：显示目前解析度
            case KeyEvent.KEYCODE_5:
                if (e.getAction() == KeyEvent.ACTION_UP) toggleInfo();
                return true;
            // 数字 2 / 8：放大框里的字往上 / 往下移
            case KeyEvent.KEYCODE_2:
                if (e.getAction() == KeyEvent.ACTION_UP) changeMagY(0.01f);
                return true;
            case KeyEvent.KEYCODE_8:
                if (e.getAction() == KeyEvent.ACTION_UP) changeMagY(-0.01f);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (e.getAction() == KeyEvent.ACTION_UP) toggleMag();
                return true;
            // 数字 4 / 6：抗蓝光减弱 / 增强
            case KeyEvent.KEYCODE_4:
                if (e.getAction() == KeyEvent.ACTION_UP) changeBlue(-1);
                return true;
            case KeyEvent.KEYCODE_6:
                if (e.getAction() == KeyEvent.ACTION_UP) changeBlue(1);
                return true;
            // 选单键 或 数字 7：叫出「设为开机主页」
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_7:
                if (e.getAction() == KeyEvent.ACTION_UP) showHomeSetupDialog();
                return true;
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_ESCAPE:
                if (e.getAction() == KeyEvent.ACTION_UP) onBackTap();
                return true;
            default:
                return true;   // 其他按键（换台、暂停等）全部忽略
        }
    }

    // ---------- 数字 5：画面下方显示即时画质，每 2 秒更新，15 秒后自动关 ----------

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
            final String hb = "心跳报告：" + Heartbeat.lastResult;
            if (inBackup) {
                infoView.setText("目前播放：备用影片（直播网络太慢或中断，每 3 分钟会再试）\n" + hb);
            } else if (fallback) {
                infoView.setText("目前播放：YouTube 网页模式（看不到画质）\n" + hb);
            } else {
                web.evaluateJavascript("qualityInfo()", new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String v) {
                        if (v == null || v.length() < 2 || "null".equals(v)) v = "\"目前画质：侦测中\"";
                        try {
                            v = new org.json.JSONArray("[" + v + "]").getString(0);   // 正确解开中文和换行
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

    // ---------- 画面上的说明（数字 0 / 9） ----------

    static final int HELP_KEYS = 0;
    static final int HELP_INSTALL = 1;
    private TextView helpView;

    static final String HELP_KEYS_TEXT =
            "遥控器操作说明\n\n"
            + "确定　　　　　　大字幕 开 / 关\n"
            + "上 / 下　　　　　大字幕 放大 / 缩小\n"
            + "左 / 右　　　　　大字幕里的字 往左 / 往右\n"
            + "2 / 8　　　　　　大字幕里的字 往上 / 往下\n"
            + "CH- / CH+（1 / 3）大字幕框 变窄 / 变宽\n"
            + "4 / 6　　　　　　抗蓝光 减弱 / 增强\n"
            + "5　　　　　　　　即时画质与心跳报告（再按一次关闭）\n"

            + "7 或 选单键　　　设为开机主页\n"
            + "9　　　　　　　　安装说明\n"
            + "0　　　　　　　　本说明\n"
            + "返回键连按两次　　退出到电视主页\n"
            + "音量、电源　　　　照常使用\n\n"
            + "（按任意键关闭）";

    static final String HELP_INSTALL_TEXT =
            "安装与设定说明\n\n"
            + "1. 新版 APK 复制到 U 盘，用文件管理器点它安装。\n"
            + "　 已装旧版：直接覆盖安装，不要先卸载。\n"
            + "2. 第一次打开：截取画面询问 → 勾「不要再显示」→「立即开始」；\n"
            + "　 存取文件询问 → 按「允许」。\n"
            + "3. 电视管家 → 自启动管理：允许「无上师电视台」，开机就会自动播放。\n"
            + "4. 备用影片：U 盘或电视内部建 LiveTV 文件夹，放 mp4，断网时自动播放。\n"
            + "5. 心跳报告：check.txt（一行 hc-ping.com 网址）放 LiveTV 文件夹，\n"
            + "　 或 Android/data/com.example.livetv/files。按 5 查看状态。\n"
            + "6. 注意：不要按「系统复位」、工厂菜单的 SHIPPING INIT / BOARD INIT。\n\n"
            + "完整说明请看「安装与操作说明」PDF。\n"
            + "（按任意键关闭）";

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
        helpView.setText(which == HELP_INSTALL ? HELP_INSTALL_TEXT : HELP_KEYS_TEXT);
        helpView.setVisibility(View.VISIBLE);
        helpView.bringToFront();
        handler.removeCallbacks(autoHideHelp);
        handler.postDelayed(autoHideHelp, 60000);   // 一分钟没按键自动关掉
    }

    private void hideHelp() {
        handler.removeCallbacks(autoHideHelp);
        if (helpView != null) helpView.setVisibility(View.GONE);
    }

    // ---------- 抗蓝光 ----------

    static final int BLUE_MAX = 5;
    /** 每一级的琥珀色滤镜浓度（0 = 关闭） */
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

    /** 叠放顺序：直播 / 备用影片 → 抗蓝光滤镜 → 大字幕框 */
    private void restack() {
        if (blueFilter != null) blueFilter.bringToFront();
        if (mirror != null) mirror.view().bringToFront();
        if (helpView != null) helpView.bringToFront();
        root.requestLayout();
        root.invalidate();
    }

    private void changeBlue(int d) {
        blueLevel = Math.max(0, Math.min(BLUE_MAX, blueLevel + d));
        getPreferences(MODE_PRIVATE).edit().putInt("blue", blueLevel).apply();
        applyBlue();
        Toast.makeText(this, blueLevel == 0 ? "抗蓝光：关闭（按 6 打开）"
                : "抗蓝光：" + blueLevel + " / " + BLUE_MAX + "（4 减弱，6 增强）", Toast.LENGTH_SHORT).show();
    }

    /**
     * 截图放大模式：放大框在最左边，如果框的右边盖到原本的繁体字幕，
     * 框会截到自己，字就会消失或重复。这里检查会不会盖到。
     */
    private boolean panelCoversSource(float s, float x, float w) {
        if (!useMirror()) return false;
        return w * s > x - 0.003f;
    }

    /** 旧设定若已经盖住原本的字幕（字会消失），自动缩小到刚好不盖到 */
    private void autoFit() {
        if (!panelCoversSource(magScale, magX, magW)) return;
        float room = magX - 0.003f;
        if (room < 0.01f) {   // 字幕位置太靠左，框再窄也放不下：把位置往右调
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
        Toast.makeText(this, "再调会盖住原本的字幕（字会消失），已到极限。\n要更大请先按 CH- 把框调窄",
                Toast.LENGTH_LONG).show();
    }

    /** 上下键调整字幕放大倍数（1.0～3.0），左右键微调对准位置 */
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

    /** 调整放大框的宽度 */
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
        Toast.makeText(this, "框宽度 " + Math.round(magW * 1000) / 10f + "%", Toast.LENGTH_SHORT).show();
    }

    /** 调整放大框里的字上下位置 */
    private void changeMagY(float d) {
        if (!magOn) return;
        magY = Math.round((magY + d) * 100f) / 100f;
        if (magY < 0f) magY = 0f;
        if (magY > 0.4f) magY = 0.4f;
        getPreferences(MODE_PRIVATE).edit().putFloat("my3", magY).apply();
        refreshMag();
        Toast.makeText(this, "上下位置 " + Math.round(magY * 100) + "%", Toast.LENGTH_SHORT).show();
    }

    /** 确定键：开 / 关左边的字幕放大镜 */
    private void toggleMag() {
        magOn = !magOn;
        if (magOn) mirrorDenied = false;   // 重新打开时，再问一次截图权限
        getPreferences(MODE_PRIVATE).edit().putBoolean("magOn3", magOn).apply();
        Toast.makeText(this, magOn ? "字幕放大：开" : "字幕放大：关", Toast.LENGTH_SHORT).show();
        if (!magOn) {
            mirror.stop();
            mirror.hide(web);
            stopService(new Intent(this, CaptureService.class));
        }
        loadPlayer();
        startMirrorIfNeeded();
    }

    private boolean useMirror() {
        return mirrorMode && !mirrorDenied;
    }

    /** 依目前设定重新排版放大框 */
    private void refreshMag() {
        if (!magOn || inBackup) return;
        if (useMirror()) {
            autoFit();
            if (mirror.isRunning()) mirror.layout(web, magScale, magX, magW, magY);
        } else if (!fallback) {
            web.evaluateJavascript("layout(" + magScale + "," + magX + "," + magW + "," + magY + ")", null);
        }
    }

    private void startMirrorIfNeeded() {
        if (!magOn || !useMirror()) {
            mirror.hide(web);
            askStorageOnce();
            return;
        }
        if (mirror.isRunning()) {
            refreshMag();
            return;
        }
        if (requestingCapture) return;   // 已经在等授权了
        try {
            requestingCapture = true;
            if (android.os.Build.VERSION.SDK_INT < 34) CaptureService.start(this);   // Android 10～13：先开好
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
            // Android 10 以上：等「截取画面」前台服务准备好再开始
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
        Toast.makeText(this, "没有允许截取画面，暂时不显示大字幕。\n按确定键两次可以再问一次。",
                Toast.LENGTH_LONG).show();
    }

    // ---------- 备用影片 ----------

    /** 每 5 秒检查：直播停住太久就切到备用影片 */
    private final Runnable stallCheck = new Runnable() {
        @Override
        public void run() {
            if (!inBackup && !fallback
                    && SystemClock.elapsedRealtime() - lastPlaying > STALL_TO_BACKUP_MS) {
                enterBackup();
            }
            handler.postDelayed(this, 5000);
        }
    };

    /** 切到备用影片；找不到影片就回传 false */
    private boolean enterBackup() {
        if (inBackup) return true;
        if (backup.refresh() == 0) {
            if (!warnedNoBackup) {
                warnedNoBackup = true;
                Toast.makeText(this, "直播停住了，但 U 盘里找不到「LiveTV」文件夹的备用影片", Toast.LENGTH_LONG).show();
            }
            return false;
        }
        inBackup = true;
        nowBackup = true;
        trialLive = false;
        handler.removeCallbacks(reloadTask);
        web.loadUrl("about:blank");
        mirror.hide(web);           // 备用影片不需要大字幕框
        backup.start();
        Toast.makeText(this, "直播讯号不稳，改播备用影片", Toast.LENGTH_LONG).show();
        handler.removeCallbacks(tryLive);
        handler.postDelayed(tryLive, RETRY_LIVE_EVERY_MS);
        return true;
    }

    /** 在备用影片后面偷偷（静音）试播直播 */
    private final Runnable tryLive = new Runnable() {
        @Override
        public void run() {
            if (!inBackup) return;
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

    /** 直播恢复：关掉备用影片，打开声音，恢复大字幕 */
    private void exitBackup() {
        inBackup = false;
        nowBackup = false;
        trialLive = false;
        handler.removeCallbacks(tryLive);
        handler.removeCallbacks(trialTimeout);
        backup.stop();
        web.evaluateJavascript("goLive()", null);
        lastPlaying = SystemClock.elapsedRealtime();
        Toast.makeText(this, "直播恢复了", Toast.LENGTH_SHORT).show();
        startMirrorIfNeeded();
        refreshMag();
    }

    /** 第一次使用时，要读 U 盘影片的权限（只问一次） */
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

    /** 返回键连按两次（2 秒内）：退出，回到电视原本的主页 */
    private void onBackTap() {
        long now = SystemClock.elapsedRealtime();
        if (now - firstBackTap < 2000) {
            firstBackTap = 0;
            exitToTvHome();
        } else {
            firstBackTap = now;
            Toast.makeText(this, "再按一次返回键，回到电视主页", Toast.LENGTH_SHORT).show();
        }
    }

    /** 退出到电视原本的主页，并暂停「自动拉回」，直到下次开机或待机唤醒 */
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
