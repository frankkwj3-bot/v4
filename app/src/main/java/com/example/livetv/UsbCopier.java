package com.example.livetv;

import android.content.Context;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * V-20：隨身碟插上電視後，自動把隨身碟裡 LiveTV 資料夾的內容（備用影片、check.txt）
 * 複製到電視裡面，不需要檔案管理器。複製完就可以拔掉隨身碟。
 *
 * 複製到哪裡：優先放電視內部儲存的 LiveTV 資料夾（解除安裝 App 也不會被刪）；
 * 沒有寫入權限的電視，改放 App 自己的資料夾 Android/data/com.example.livetv/files。
 * 已經一樣（同檔名、同大小）的檔案不會重複複製。
 */
class UsbCopier {

    private static volatile boolean busy = false;
    private static final Handler main = new Handler(Looper.getMainLooper());

    /** 在背景檢查一次；正在複製中就跳過 */
    static void checkAsync(final Context c) {
        if (busy) return;
        busy = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    copyAll(c.getApplicationContext());
                } catch (Throwable ignored) {
                } finally {
                    busy = false;
                }
            }
        }, "usb-copy").start();
    }

    private static void copyAll(Context ctx) {
        File internal = Environment.getExternalStorageDirectory();
        File[] vols = new File("/storage").listFiles();
        if (vols == null) return;
        for (File v : vols) {
            String n = v.getName();
            if ("self".equals(n) || "emulated".equals(n)) continue;
            File src = new File(v, BackupPlayer.FOLDER);
            File[] files = src.listFiles();
            if (files == null || files.length == 0) continue;
            File dest = targetDir(ctx, internal);
            if (dest == null) return;
            copyFolder(ctx, files, dest);
        }
    }

    /** 能寫電視內部 LiveTV 就用它；不能就用 App 自己的資料夾 */
    private static File targetDir(Context ctx, File internal) {
        File d = new File(internal, BackupPlayer.FOLDER);
        if ((d.isDirectory() || d.mkdirs()) && d.canWrite()) {
            File probe = new File(d, ".w");
            try {
                if (probe.createNewFile() || probe.exists()) {
                    probe.delete();
                    return d;
                }
            } catch (Exception ignored) {
            }
        }
        File app = ctx.getExternalFilesDir(null);
        if (app != null && (app.isDirectory() || app.mkdirs())) return app;
        return null;
    }

    private static boolean wanted(File f) {
        String n = f.getName().toLowerCase();
        return f.isFile() && (n.equals(Heartbeat.FILE) || n.endsWith(".mp4") || n.endsWith(".mkv")
                || n.endsWith(".ts") || n.endsWith(".mov") || n.endsWith(".avi") || n.endsWith(".m4v"));
    }

    private static void copyFolder(Context ctx, File[] files, File dest) {
        int done = 0, failed = 0;
        boolean announced = false;
        for (File f : files) {
            if (!wanted(f)) continue;
            File out = new File(dest, f.getName());
            if (out.isFile() && out.length() == f.length()) continue;   // 已經有了
            // check.txt：電視裡已經有就不覆蓋，免得插錯隨身碟把別臺的網址換進來
            if (Heartbeat.FILE.equalsIgnoreCase(f.getName()) && out.isFile()) continue;
            if (!enoughSpace(dest, f.length())) {
                toast(ctx, "電視空間不夠，沒有複製：" + f.getName());
                failed++;
                continue;
            }
            if (!announced) {
                toast(ctx, "正在從隨身碟複製 LiveTV 到電視，請先不要拔隨身碟……");
                announced = true;
            }
            if (copyFile(f, out)) done++;
            else failed++;
        }
        if (done > 0 || failed > 0) {
            toast(ctx, failed == 0
                    ? "已複製 " + done + " 個檔案到電視，可以拔掉隨身碟了"
                    : "複製完成 " + done + " 個，失敗 " + failed + " 個");
        }
    }

    private static boolean enoughSpace(File dir, long need) {
        try {
            StatFs s = new StatFs(dir.getAbsolutePath());
            return s.getAvailableBytes() > need + 100L * 1024 * 1024;   // 至少留 100 MB
        } catch (Exception e) {
            return true;
        }
    }

    /** 先寫成暫存檔，完整複製後才改名，拔掉隨身碟也不會留下壞檔 */
    private static boolean copyFile(File src, File out) {
        File tmp = new File(out.getParentFile(), out.getName() + ".part");
        InputStream in = null;
        OutputStream os = null;
        try {
            in = new FileInputStream(src);
            os = new FileOutputStream(tmp);
            byte[] buf = new byte[256 * 1024];
            int r;
            while ((r = in.read(buf)) > 0) os.write(buf, 0, r);
            os.flush();
            os.close();
            os = null;
            if (tmp.length() != src.length()) {
                tmp.delete();
                return false;
            }
            if (out.exists()) out.delete();
            return tmp.renameTo(out);
        } catch (Exception e) {
            tmp.delete();
            return false;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Exception ignored) {
            }
            try {
                if (os != null) os.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static void toast(final Context ctx, final String s) {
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
