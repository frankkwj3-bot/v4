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
 * V-20：U 盘插上电视后，自动把 U 盘里 LiveTV 文件夹的内容（备用影片、check.txt）
 * 复制到电视里面，不需要文件管理器。复制完就可以拔掉 U 盘。
 *
 * 复制到哪里：优先放电视内部存储的 LiveTV 文件夹（卸载 App 也不会被删）；
 * 没有写入权限的电视，改放 App 自己的文件夹 Android/data/com.example.livetv/files。
 * 已经一样（同档名、同大小）的档案不会重复复制。
 */
class UsbCopier {

    private static volatile boolean busy = false;
    private static final Handler main = new Handler(Looper.getMainLooper());

    /** 在背景检查一次；正在复制中就跳过 */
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

    /** 能写电视内部 LiveTV 就用它；不能就用 App 自己的文件夹 */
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
            if (out.isFile() && out.length() == f.length()) continue;   // 已经有了
            // check.txt：电视里已经有就不覆盖，免得插错 U 盘把别台的网址换进来
            if (Heartbeat.FILE.equalsIgnoreCase(f.getName()) && out.isFile()) continue;
            if (!enoughSpace(dest, f.length())) {
                toast(ctx, "电视空间不够，没有复制：" + f.getName());
                failed++;
                continue;
            }
            if (!announced) {
                toast(ctx, "正在从 U 盘复制 LiveTV 到电视，请先不要拔 U 盘……");
                announced = true;
            }
            if (copyFile(f, out)) done++;
            else failed++;
        }
        if (done > 0 || failed > 0) {
            toast(ctx, failed == 0
                    ? "已复制 " + done + " 个档案到电视，可以拔掉 U 盘了"
                    : "复制完成 " + done + " 个，失败 " + failed + " 个");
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

    /** 先写成暂存档，完整复制后才改名，拔掉 U 盘也不会留下坏档 */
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
