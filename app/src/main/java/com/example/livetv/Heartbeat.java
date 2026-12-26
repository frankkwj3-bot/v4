package com.example.livetv;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * 心跳報告（V-16）：每 5 分鐘連一次 Healthchecks.io 的網址，報告電視狀態。
 *
 * 設定方法：在隨身碟（或電視）的 LiveTV 資料夾放一個 check.txt，
 * 裡面寫一行網址，例如 https://hc-ping.com/xxxxxxxx-xxxx-...
 * App 讀到一次後會記住，之後拔掉隨身碟也會繼續報告。
 * 想停止報告：check.txt 裡寫 off。
 *
 * 正常 → 連網址本身；不正常（備用影片、卡住、退出、待機）→ 連「網址/fail」，
 * 網站會馬上通知。電視斷電或斷網 → 網站等不到心跳，也會通知。
 */
class Heartbeat {

    static final long EVERY_MS = 5 * 60 * 1000;     // 每 5 分鐘報告一次
    static final long FIRST_MS = 2 * 60 * 1000;     // 開機 2 分鐘後第一次報告
    static final long PLAY_OK_MS = 2 * 60 * 1000;   // 2 分鐘內有播放回報才算正常
    static final String FILE = "check.txt";

    static volatile String lastResult = "未設定";

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean running = false;
    private volatile boolean turnedOff = false;
    private Thread thread;

    Heartbeat(Context c) {
        ctx = c.getApplicationContext();
    }

    void start() {
        if (running) return;
        running = true;
        thread = new Thread(new Runnable() {
            @Override
            public void run() {
                sleep(FIRST_MS);
                while (running) {
                    try {
                        beat();
                    } catch (Throwable ignored) {
                    }
                    sleep(EVERY_MS);
                }
            }
        }, "heartbeat");
        thread.setDaemon(true);
        thread.start();
    }

    void stop() {
        running = false;
        if (thread != null) thread.interrupt();
    }

    private void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    private void beat() {
        turnedOff = false;
        String url = findUrl();
        if (url == null) {
            if (turnedOff) {
                lastResult = "已關閉（check.txt 寫的是 off）";
            } else if (!canReadStorage()) {
                lastResult = "未設定（沒有儲存權限，請把 check.txt 放到 Android/data/com.example.livetv/files）";
            } else {
                lastResult = "未設定（找不到 check.txt，請確認檔名不是 check.txt.txt）";
            }
            return;
        }
        String[] st = status();
        boolean ok = "ok".equals(st[0]);
        String target = ok ? url : url + "/fail";
        String body = st[1] + "\n版本 " + version()
                + "\n開機 " + (SystemClock.elapsedRealtime() / 60000) + " 分鐘";
        int code = send(target, body);
        lastResult = (code >= 200 && code < 300 ? "已報告：" : "報告失敗(" + code + ")：") + st[1];
    }

    /** 判斷目前狀態：{"ok"/"fail", 說明} */
    private String[] status() {
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        boolean screenOn = pm == null || pm.isInteractive();
        if (!screenOn) return new String[]{"fail", "電視待機（螢幕關閉）"};
        if (MainActivity.userPaused) return new String[]{"ok", "有人按了暫停（30 分鐘內會自動繼續播放）"};
        if (HdmiWatcher.active) return new String[]{"ok", "正在播放 HDMI 外接畫面（" + HdmiWatcher.activeName + "）"};
        if (MainActivity.nowBackup) return new String[]{"fail", "直播中斷，正在播放備用影片"};
        if (!MainActivity.visible) {
            if (MainActivity.userExited) return new String[]{"fail", "已退出到電視主頁（主頁鍵或選單）"};
            return new String[]{"fail", "播放畫面不在最前面"};
        }
        long since = SystemClock.elapsedRealtime() - MainActivity.lastPlayingAt;
        if (MainActivity.lastPlayingAt == 0 || since > PLAY_OK_MS) {
            return new String[]{"fail", "直播卡住（" + (since / 1000) + " 秒沒有畫面）"};
        }
        return new String[]{"ok", "直播正常"};
    }

    private int send(String target, String body) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(target).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(15000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
            byte[] b = body.getBytes("UTF-8");
            c.setFixedLengthStreamingMode(b.length);
            OutputStream os = c.getOutputStream();
            os.write(b);
            os.close();
            return c.getResponseCode();
        } catch (Exception e) {
            return -1;   // 沒網路
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** 找 check.txt；找到就記住，找不到就用之前記住的網址 */
    private String findUrl() {
        SharedPreferences p = ctx.getSharedPreferences("hb", Context.MODE_PRIVATE);
        String saved = p.getString("url", null);
        String found = readCheckFile();
        if (found != null) {
            if ("off".equalsIgnoreCase(found)) {
                turnedOff = true;
                if (saved != null) {
                    p.edit().remove("url").apply();
                    toast("播放情況報告已關閉");
                }
                return null;
            }
            if (!found.equals(saved)) {
                p.edit().putString("url", found).apply();
                toast("播放情況報告已開啟（每 5 分鐘回報一次）");
            }
            return found;
        }
        return saved;
    }

    /**
     * V-29：先讀電視自己的 check.txt，電視裡沒有才讀隨身碟的。
     * 這樣拿裝著別臺電視 check.txt 的隨身碟來安裝或更新，也不會把這臺的網址換掉。
     */
    private String readCheckFile() {
        File internal = Environment.getExternalStorageDirectory();
        String s = readUrl(new File(new File(internal, BackupPlayer.FOLDER), FILE));
        if (s == null) s = readUrl(new File(internal, FILE));
        if (s != null) return s;
        File[] appDirs = ctx.getExternalFilesDirs(null);
        if (appDirs != null) {
            for (File d : appDirs) {
                if (d == null) continue;
                s = readUrl(new File(d, FILE));
                if (s != null) return s;
            }
        }
        // 電視裡沒有，而且之前也沒記住網址：才讀隨身碟（第一次設定用）
        SharedPreferences p = ctx.getSharedPreferences("hb", Context.MODE_PRIVATE);
        if (p.getString("url", null) != null) return null;
        File[] vols = new File("/storage").listFiles();
        if (vols != null) {
            for (File v : vols) {
                String n = v.getName();
                if ("self".equals(n) || "emulated".equals(n)) continue;
                s = readUrl(new File(new File(v, BackupPlayer.FOLDER), FILE));
                if (s == null) s = readUrl(new File(v, FILE));
                if (s != null) return s;
            }
        }
        return null;
    }

    private String readUrl(File f) {
        if (!f.isFile()) return null;
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String line;
            try {
                while ((line = r.readLine()) != null) {
                    line = line.replace("\uFEFF", "").trim();
                    if (line.equalsIgnoreCase("off")) return "off";
                    if (line.startsWith("https://") || line.startsWith("http://")) {
                        while (line.endsWith("/")) line = line.substring(0, line.length() - 1);
                        return line;
                    }
                }
            } finally {
                r.close();
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private boolean canReadStorage() {
        if (android.os.Build.VERSION.SDK_INT < 23) return true;
        return ctx.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private String version() {
        try {
            return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    private void toast(final String s) {
        main.post(new Runnable() {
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
