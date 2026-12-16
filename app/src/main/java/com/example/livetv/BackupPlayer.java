package com.example.livetv;

import android.content.Context;
import android.graphics.Color;
import android.media.MediaPlayer;
import android.os.Environment;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.VideoView;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 备用影片：直播讯号太弱或中断时，改播 U 盘（或电视里）的影片，循环播放。
 *
 * 影片放法：有「LiveTV」文件夹就播里面的影片；没有的话，就播 U 盘最外层的影片。
 * 有好几个影片的话，会依档名顺序轮流播放。
 */
public class BackupPlayer {

    static final String FOLDER = "LiveTV";

    private final Context ctx;
    private final FrameLayout box;
    private final VideoView video;
    private final List<File> files = new ArrayList<>();
    private int index = 0;
    private boolean playing = false;

    BackupPlayer(Context c, FrameLayout root) {
        ctx = c;
        box = new FrameLayout(c);
        box.setBackgroundColor(Color.BLACK);
        box.setVisibility(View.GONE);
        video = new VideoView(c);
        video.setFocusable(false);
        box.addView(video, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        root.addView(box, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        video.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
            @Override
            public void onCompletion(MediaPlayer mp) {
                playNext();
            }
        });
        video.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            @Override
            public boolean onError(MediaPlayer mp, int what, int extra) {
                if (files.size() > 1) playNext();
                else playAt(index);   // 只有一个就重新播
                return true;
            }
        });
    }

    /** 重新找一次影片（U 盘可能后来才插上） */
    int refresh() {
        files.clear();
        List<File> roots = new ArrayList<>();
        // 1. U 盘、电视内部空间的最外层
        File storage = new File("/storage");
        File[] vols = storage.listFiles();
        if (vols != null) {
            for (File v : vols) {
                String n = v.getName();
                if (!"self".equals(n) && !"emulated".equals(n)) roots.add(v);
            }
        }
        roots.add(Environment.getExternalStorageDirectory());
        for (File r : roots) addVideos(new File(r, FOLDER));
        // 没有 LiveTV 文件夹的话，改用 U 盘（或电视）最外层的影片
        if (files.isEmpty()) {
            for (File r : roots) addVideos(r);
        }
        // 2. App 自己的文件夹（不需要权限）：Android/data/com.example.livetv/files
        File[] appDirs = ctx.getExternalFilesDirs(null);
        if (appDirs != null) {
            for (File d : appDirs) if (d != null) addVideos(d);
        }
        return files.size();
    }

    private void addVideos(File dir) {
        File[] list = dir.listFiles();
        if (list == null) return;
        Arrays.sort(list);
        for (File f : list) {
            String n = f.getName().toLowerCase();
            if (f.isFile() && (n.endsWith(".mp4") || n.endsWith(".mkv") || n.endsWith(".ts")
                    || n.endsWith(".mov") || n.endsWith(".avi") || n.endsWith(".m4v"))) {
                if (!files.contains(f)) files.add(f);
            }
        }
    }

    boolean hasFiles() {
        return !files.isEmpty();
    }

    boolean isPlaying() {
        return playing;
    }

    void start() {
        if (files.isEmpty()) return;
        playing = true;
        box.setVisibility(View.VISIBLE);
        if (index >= files.size()) index = 0;
        playAt(index);
    }

    private void playNext() {
        if (files.isEmpty()) return;
        index = (index + 1) % files.size();
        playAt(index);
    }

    private void playAt(int i) {
        if (!playing || files.isEmpty()) return;
        try {
            video.setVideoPath(files.get(i).getAbsolutePath());
            video.start();
        } catch (Exception ignored) {
        }
    }

    void stop() {
        playing = false;
        try {
            video.stopPlayback();
        } catch (Exception ignored) {
        }
        box.setVisibility(View.GONE);
    }
}
