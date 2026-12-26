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
 * 心跳报告（V-16）：每 5 分钟连一次 Healthchecks.io 的网址，报告电视状态。
 *
 * 设定方法：在 U 盘（或电视）的 LiveTV 文件夹放一个 check.txt，
 * 里面写一行网址，例如 https://hc-ping.com/xxxxxxxx-xxxx-...
 * App 读到一次后会记住，之后拔掉 U 盘也会继续报告。
 * 想停止报告：check.txt 里写 off。
 *
 * 正常 → 连网址本身；不正常（备用影片、卡住、退出、待机）→ 连「网址/fail」，
 * 网站会马上通知。电视断电或断网 → 网站等不到心跳，也会通知。
 */
class Heartbeat {

    static final long EVERY_MS = 5 * 60 * 1000;     // 每 5 分钟报告一次
    static final long FIRST_MS = 2 * 60 * 1000;     // 开机 2 分钟后第一次报告
    static final long PLAY_OK_MS = 2 * 60 * 1000;   // 2 分钟内有播放回报才算正常
    static final String FILE = "check.txt";

    static volatile String lastResult = "未设定";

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
                lastResult = "已关闭（check.txt 写的是 off）";
            } else if (!canReadStorage()) {
                lastResult = "未设定（没有存储权限，请把 check.txt 放到 Android/data/com.example.livetv/files）";
            } else {
                lastResult = "未设定（找不到 check.txt，请确认档名不是 check.txt.txt）";
            }
            return;
        }
        String[] st = status();
        boolean ok = "ok".equals(st[0]);
        String target = ok ? url : url + "/fail";
        String body = st[1] + "\n版本 " + version()
                + "\n开机 " + (SystemClock.elapsedRealtime() / 60000) + " 分钟";
        int code = send(target, body);
        lastResult = (code >= 200 && code < 300 ? "已报告：" : "报告失败(" + code + ")：") + st[1];
    }

    /** 判断目前状态：{"ok"/"fail", 说明} */
    private String[] status() {
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        boolean screenOn = pm == null || pm.isInteractive();
        if (!screenOn) return new String[]{"fail", "电视待机（屏幕关闭）"};
        if (HdmiWatcher.active) return new String[]{"ok", "正在播放 HDMI 外接画面（" + HdmiWatcher.activeName + "）"};
        if (MainActivity.nowBackup) return new String[]{"fail", "直播中断，正在播放备用影片"};
        if (!MainActivity.visible) {
            if (MainActivity.userExited) return new String[]{"fail", "已退出到电视主页（主页键或选单）"};
            return new String[]{"fail", "播放画面不在最前面"};
        }
        long since = SystemClock.elapsedRealtime() - MainActivity.lastPlayingAt;
        if (MainActivity.lastPlayingAt == 0 || since > PLAY_OK_MS) {
            return new String[]{"fail", "直播卡住（" + (since / 1000) + " 秒没有画面）"};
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
            return -1;   // 没网络
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** 找 check.txt；找到就记住，找不到就用之前记住的网址 */
    private String findUrl() {
        SharedPreferences p = ctx.getSharedPreferences("hb", Context.MODE_PRIVATE);
        String saved = p.getString("url", null);
        String found = readCheckFile();
        if (found != null) {
            if ("off".equalsIgnoreCase(found)) {
                turnedOff = true;
                if (saved != null) {
                    p.edit().remove("url").apply();
                    toast("心跳报告已关闭");
                }
                return null;
            }
            if (!found.equals(saved)) {
                p.edit().putString("url", found).apply();
                toast("心跳报告已开启（每 5 分钟报告一次）");
            }
            return found;
        }
        return saved;
    }

    /**
     * V-29：先读电视自己的 check.txt，电视里没有才读 U 盘的。
     * 这样拿装着别台电视 check.txt 的 U 盘来安装或更新，也不会把这台的网址换掉。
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
        // 电视里没有，而且之前也没记住网址：才读 U 盘（第一次设定用）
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
