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
 * 備用影片：直播訊號太弱或中斷時，改播隨身碟（或電視裡）的影片，迴圈播放。
 *
 * 影片放法：有「LiveTV」資料夾就播裡面的影片；沒有的話，就播隨身碟最外層的影片。
 * 有好幾個影片的話，會依檔名順序輪流播放。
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
                else playAt(index);   // 只有一個就重新播
                return true;
            }
        });
    }

    /** 重新找一次影片（隨身碟可能後來才插上） */
    int refresh() {
        files.clear();
        List<File> roots = new ArrayList<>();
        // 1. 隨身碟、電視內部空間的最外層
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
        // 沒有 LiveTV 資料夾的話，改用隨身碟（或電視）最外層的影片
        if (files.isEmpty()) {
            for (File r : roots) addVideos(r);
        }
        // 2. App 自己的資料夾（不需要權限）：Android/data/com.example.livetv/files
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
