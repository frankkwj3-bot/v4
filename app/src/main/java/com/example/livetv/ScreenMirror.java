package com.example.livetv;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.util.DisplayMetrics;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;

/**
 * 參考 V10.exe 的做法：擷取電視畫面上「繁體字幕那一塊」，放大顯示在左邊。
 * 只播一路直播，所以字幕跟畫面永遠同步，也比較省網路和記憶體。
 *
 * 版面：直播畫面保持全屏，放大框蓋在最左邊的空白處（跟 V10.exe 一樣），
 * 只要放大框的寬度不超過字幕的位置，就不會出現「鏡中鏡」。
 */
public class ScreenMirror implements TextureView.SurfaceTextureListener {

    private final Activity act;
    private final TextureView view;
    private final int W, H, dpi;
    private MediaProjection projection;
    private VirtualDisplay display;
    private Surface surface;

    // V-50：下方英文字幕放大框（第二個擷取畫面）
    private final TextureView enView;
    private VirtualDisplay enDisplay;
    private Surface enSurface;
    private boolean enWanted = false;
    private int lastPw = 0;          // 左邊中文放大框的寬度（英文框排在它右邊）

    ScreenMirror(Activity a, FrameLayout root) {
        act = a;
        DisplayMetrics m = new DisplayMetrics();
        a.getWindowManager().getDefaultDisplay().getRealMetrics(m);
        W = m.widthPixels;
        H = m.heightPixels;
        dpi = m.densityDpi;
        view = new TextureView(a);
        view.setSurfaceTextureListener(this);
        view.setVisibility(View.GONE);
        root.addView(view, new FrameLayout.LayoutParams(1, FrameLayout.LayoutParams.MATCH_PARENT));

        enView = new TextureView(a);
        enView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
                tryCreateEn();
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
                try {
                    st.setDefaultBufferSize(W, H);
                } catch (Exception ignored) {
                }
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                releaseEn();
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture st) {
            }
        });
        enView.setVisibility(View.GONE);
        root.addView(enView, new FrameLayout.LayoutParams(1, 1,
                android.view.Gravity.BOTTOM | android.view.Gravity.LEFT));

        // V-57：調整下方放大時，在框外畫一圈黃線，看得出框變高、變矮、變寬、變窄
        enBorder = new View(a);
        android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
        gd.setColor(android.graphics.Color.TRANSPARENT);
        gd.setStroke(Math.max(2, Math.round(m.density * 3)), android.graphics.Color.YELLOW);
        enBorder.setBackground(gd);
        enBorder.setVisibility(View.GONE);
        root.addView(enBorder, new FrameLayout.LayoutParams(1, 1,
                android.view.Gravity.BOTTOM | android.view.Gravity.LEFT));
    }

    // ===== V-53：自動跟蹤外文那一行的高低 =====
    // 每秒用一張很小的截圖（480×270）找出字幕各行的位置，把結果交給 MainActivity。
    interface LineListener {
        /** centers = 找到的各行中心（影片高度的比例，由上到下） */
        void onLines(float[] centers, float blockTop);
    }

    private static final int TW = 480, TH = 270;
    private android.media.ImageReader trackReader;
    private VirtualDisplay trackDisplay;
    private android.os.HandlerThread trackThread;
    private android.os.Handler trackHandler;
    private volatile LineListener trackListener;
    private volatile float trackX0 = 0.115f, trackX1 = 0.445f;          // 要找的那一欄（畫面寬的比例）
    private volatile int skipTop = -1, skipBottom = -1; // 放大框自己的位置（不要找）
    private volatile boolean trackBusy = false;

    void startTrack(LineListener l) {
        trackListener = l;
        if (projection == null || trackDisplay != null) return;
        try {
            trackThread = new android.os.HandlerThread("livetv-track");
            trackThread.start();
            trackHandler = new android.os.Handler(trackThread.getLooper());
            trackReader = android.media.ImageReader.newInstance(TW, TH, android.graphics.PixelFormat.RGBA_8888, 2);
            trackReader.setOnImageAvailableListener(new android.media.ImageReader.OnImageAvailableListener() {
                @Override
                public void onImageAvailable(android.media.ImageReader r) {
                    android.media.Image img = null;
                    try {
                        img = r.acquireLatestImage();
                        if (img == null) return;
                        // 拿到一張就先停止擷取，省電省記憶體，一秒後再拿下一張
                        try {
                            if (trackDisplay != null) trackDisplay.setSurface(null);
                        } catch (Exception ignored) {
                        }
                        final float[] c = findLines(img);
                        final float bt = lastBlockTop;
                        final LineListener ll = trackListener;
                        if (ll != null && c != null) act.runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                ll.onLines(c, bt);
                            }
                        });
                    } catch (Exception ignored) {
                    } finally {
                        if (img != null) img.close();
                        trackBusy = false;
                    }
                }
            }, trackHandler);
            trackDisplay = projection.createVirtualDisplay("livetv-track", TW, TH, Math.max(1, dpi * TW / W),
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, null, null, null);
            trackHandler.postDelayed(trackTick, 1000);
        } catch (Exception e) {
            stopTrack();
        }
    }

    private final Runnable trackTick = new Runnable() {
        @Override
        public void run() {
            if (trackDisplay == null || trackHandler == null) return;
            if (!trackBusy && (enView.getVisibility() == View.VISIBLE || view.getVisibility() == View.VISIBLE)) {
                try {
                    trackBusy = true;
                    trackDisplay.setSurface(trackReader.getSurface());
                } catch (Exception e) {
                    trackBusy = false;
                }
            }
            trackHandler.postDelayed(this, 1000);
        }
    };

    void stopTrack() {
        trackListener = null;
        if (trackHandler != null) trackHandler.removeCallbacksAndMessages(null);
        try {
            if (trackDisplay != null) trackDisplay.release();
        } catch (Exception ignored) {
        }
        trackDisplay = null;
        try {
            if (trackReader != null) trackReader.close();
        } catch (Exception ignored) {
        }
        trackReader = null;
        try {
            if (trackThread != null) trackThread.quitSafely();
        } catch (Exception ignored) {
        }
        trackThread = null;
        trackHandler = null;
        trackBusy = false;
    }

    private volatile float lastBlockTop = -1f;   // 橫排字幕區頂端（畫面像素），-1 = 沒找到

    // ===== V-54：左邊大字幕的下緣 =====
    private float lastS = 1f, lastSy = 0f;
    private int leftH = -1;

    /** blockTop = 橫排字幕區頂端（畫面像素）；放大框只畫到它上面，下面露出原畫面。-1 = 不切 */
    void setLeftBottom(float blockTop) {
        int h;
        if (blockTop < 0) h = -1;
        else {
            h = Math.round((blockTop - H * 0.01f - lastSy) * lastS);
            if (h > H || h < H / 4) h = -1;          // 算出來怪怪的就不切
        }
        if (Math.abs(h - leftH) < H / 100 && (h < 0) == (leftH < 0)) return;   // 差一點點就不動，免得閃
        leftH = h;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) view.getLayoutParams();
        lp.height = h < 0 ? FrameLayout.LayoutParams.MATCH_PARENT : h;
        lp.gravity = android.view.Gravity.TOP | android.view.Gravity.LEFT;
        view.setLayoutParams(lp);
        applyLeftMatrix();
    }

    private int lastPwM = 1;

    private void applyLeftMatrix() {
        int ph = leftH < 0 ? H : leftH;
        Matrix m = new Matrix();
        m.setScale(lastS * W / lastPwM, lastS * H / ph);
        m.postTranslate(-lastSx * lastS, -lastSy * lastS);
        view.setTransform(m);
        view.invalidate();
    }

    private float lastSx = 0f;

    boolean isTracking() {
        return trackDisplay != null;
    }

    /** 在那一欄裡，一列一列數「字的邊緣」有多少，字多的列連在一起就是一行字 */
    private float[] findLines(android.media.Image img) {
        android.media.Image.Plane pl = img.getPlanes()[0];
        java.nio.ByteBuffer buf = pl.getBuffer();
        int ps = pl.getPixelStride(), rs = pl.getRowStride();
        int x0 = Math.max(1, Math.round(trackX0 * TW)), x1 = Math.min(TW - 1, Math.round(trackX1 * TW));
        if (x1 - x0 < 20) return null;
        int y0 = Math.round(TH * 0.45f), y1 = TH - 1;
        int st = skipTop >= 0 ? skipTop * TH / H : -1, sb = skipBottom >= 0 ? skipBottom * TH / H : -1;
        int need = Math.max(4, (x1 - x0) / 20);
        boolean[] text = new boolean[TH];
        // 橫排字幕區的頂端：固定看畫面左半（6%～45%），跟下方放大選哪一欄無關
        int bx0 = Math.round(TW * 0.06f), bx1 = Math.round(TW * 0.45f);
        int wideNeed = Math.max(12, (bx1 - bx0) / 6);
        int blockTopY = -1, wideRun = 0;
        for (int y = Math.round(TH * 0.47f); y < y1 && blockTopY < 0; y++) {
            if (st >= 0 && y >= st - 1 && y <= sb + 1) { wideRun = 0; continue; }
            int base = y * rs, cnt = 0, prev = -1;
            for (int x = bx0; x < bx1; x++) {
                int i = base + x * ps;
                int l = ((buf.get(i) & 255) * 3 + (buf.get(i + 1) & 255) * 6 + (buf.get(i + 2) & 255)) / 10;
                if (prev >= 0 && Math.abs(l - prev) > 48) cnt++;
                prev = l;
            }
            // 連續 3 列都有很多字的邊緣才算（直排字只有窄窄一條，不會算進來）
            if (cnt >= wideNeed) {
                if (++wideRun >= 3) blockTopY = y - 2;
            } else wideRun = 0;
        }
        for (int y = y0; y < y1; y++) {
            if (st >= 0 && y >= st - 1 && y <= sb + 1) continue;
            int base = y * rs, cnt = 0, prev = -1;
            for (int x = x0; x < x1; x++) {
                int i = base + x * ps;
                int l = ((buf.get(i) & 255) * 3 + (buf.get(i + 1) & 255) * 6 + (buf.get(i + 2) & 255)) / 10;
                if (prev >= 0 && Math.abs(l - prev) > 48) cnt++;
                prev = l;
            }
            text[y] = cnt >= need;
        }
        lastBlockTop = blockTopY < 0 ? -1f : blockTopY * (float) H / TH;
        // 一行字中間偶爾有 1 列空白，補起來
        for (int y = y0 + 1; y < y1 - 1; y++)
            if (!text[y] && text[y - 1] && text[y + 1]) text[y] = true;
        float vh = Math.min(H, W * 9f / 16f), oy = (H - vh) / 2f;
        float[] tmp = new float[40];
        int n = 0;
        for (int y = y0; y < y1 && n < tmp.length; ) {
            if (!text[y]) {
                y++;
                continue;
            }
            int a = y;
            while (y < y1 && text[y]) y++;
            int len = y - a;
            if (len >= 3 && len <= TH / 12) {
                float cy = (a + y) / 2f * H / TH;     // 畫面座標
                tmp[n++] = (cy - oy) / vh;              // 換成影片比例
            }
        }
        float[] out = new float[n];
        System.arraycopy(tmp, 0, out, 0, n);
        return out;
    }

    private final View enBorder;
    private boolean borderWanted = false;

    View enBorder() {
        return enBorder;
    }

    void showEnBorder(boolean on) {
        borderWanted = on;
        syncBorder();
    }

    private void syncBorder() {
        boolean vis = borderWanted && enView.getVisibility() == View.VISIBLE;
        if (vis) {
            FrameLayout.LayoutParams e = (FrameLayout.LayoutParams) enView.getLayoutParams();
            FrameLayout.LayoutParams b = (FrameLayout.LayoutParams) enBorder.getLayoutParams();
            b.width = e.width;
            b.height = e.height;
            b.gravity = e.gravity;
            b.leftMargin = e.leftMargin;
            b.topMargin = e.topMargin;
            b.bottomMargin = e.bottomMargin;
            enBorder.setLayoutParams(b);
            enBorder.bringToFront();
        }
        enBorder.setVisibility(vis ? View.VISIBLE : View.GONE);
    }

    View enView() {
        return enView;
    }

    /** 有些電視不允許同時擷取兩份畫面，這時英文框就不會出現 */
    boolean enFailed = false;

    private void tryCreateEn() {
        if (!enWanted || projection == null || enDisplay != null || !enView.isAvailable()) return;
        try {
            SurfaceTexture st = enView.getSurfaceTexture();
            st.setDefaultBufferSize(W, H);
            enSurface = new Surface(st);
            enDisplay = projection.createVirtualDisplay("livetv-en", W, H, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, enSurface, null, null);
            enFailed = enDisplay == null;
        } catch (Exception e) {
            enFailed = true;
            enDisplay = null;
        }
    }

    private void releaseEn() {
        try {
            if (enDisplay != null) enDisplay.release();
        } catch (Exception ignored) {
        }
        enDisplay = null;
        try {
            if (enSurface != null) enSurface.release();
        } catch (Exception ignored) {
        }
        enSurface = null;
    }

    void hideEn() {
        stopTrack();
        enWanted = false;
        enView.setVisibility(View.GONE);
        enBorder.setVisibility(View.GONE);
        releaseEn();
    }

    /**
     * 下方英文字幕放大框：x0, y0 = 英文那一行在影片中的左上角，w, h = 擷取的寬、高（都是影片寬 / 高的比例）。
     * 框排在左邊中文放大框的右邊、畫面最下方，自動放到最大（高度最多畫面的 25%）。
     */
    void layoutEn(float x0, float y0, float w, float h) {
        enWanted = true;
        float vw = W;
        float vh = Math.min(H, vw * 9f / 16f);
        float oy = (H - vh) / 2f;
        int margin = Math.round(W * 0.01f);
        float availW = W - lastPw - margin * 2;
        float s = Math.min(availW / (w * vw), H * 0.25f / (h * vh));
        if (s < 1f) s = 1f;
        int pw = Math.max(1, Math.round(w * vw * s));
        int ph = Math.max(1, Math.round(h * vh * s));
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) enView.getLayoutParams();
        lp.width = pw;
        lp.height = ph;
        lp.leftMargin = lastPw + margin;
        // V-52：要放大的那一行如果太低（會被放大框自己蓋住），放大框就改放在「那一行的正上方」，
        // 不跳到畫面最上面，免得蓋住台標和日期
        float srcTop = oy + y0 * vh;
        float srcBottom = oy + (y0 + h) * vh;
        boolean above = srcBottom > H - ph - margin;
        lp.gravity = (above ? android.view.Gravity.TOP : android.view.Gravity.BOTTOM) | android.view.Gravity.LEFT;
        lp.topMargin = above ? Math.max(margin, Math.round(srcTop - ph - margin)) : 0;
        lp.bottomMargin = 0;   // V-53：貼齊螢幕最下緣
        enView.setLayoutParams(lp);
        enView.setVisibility(View.VISIBLE);
        syncBorder();
        trackX0 = x0;
        trackX1 = Math.min(1f, x0 + w);
        skipTop = above ? lp.topMargin : H - ph;
        skipBottom = above ? lp.topMargin + ph : H;

        float sx = x0 * vw;
        float sy = oy + y0 * vh;
        Matrix m = new Matrix();
        m.setScale(s * W / pw, s * H / ph);
        m.postTranslate(-sx * s, -sy * s);
        enView.setTransform(m);
        enView.invalidate();
        tryCreateEn();
    }

    /** 抗藍光濾鏡要放在放大框下面，免得框裡的字被染兩次色 */
    View view() {
        return view;
    }

    Intent captureIntent() {
        MediaProjectionManager mpm = (MediaProjectionManager) act.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        return mpm.createScreenCaptureIntent();
    }

    boolean start(int resultCode, Intent data) {
        try {
            MediaProjectionManager mpm = (MediaProjectionManager) act.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            projection = mpm.getMediaProjection(resultCode, data);
        } catch (Exception e) {
            projection = null;
        }
        if (projection == null) return false;
        view.setVisibility(View.VISIBLE);
        tryCreateDisplay();
        return true;
    }

    boolean isRunning() {
        return projection != null;
    }

    private void tryCreateDisplay() {
        if (projection == null || display != null || !view.isAvailable()) return;
        try {
            SurfaceTexture st = view.getSurfaceTexture();
            st.setDefaultBufferSize(W, H);
            surface = new Surface(st);
            display = projection.createVirtualDisplay("livetv-mag", W, H, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, null);
        } catch (Exception ignored) {
        }
    }

    void stop() {
        stopTrack();
        releaseEn();
        try {
            if (display != null) display.release();
        } catch (Exception ignored) {
        }
        display = null;
        try {
            if (surface != null) surface.release();
        } catch (Exception ignored) {
        }
        surface = null;
        try {
            if (projection != null) projection.stop();
        } catch (Exception ignored) {
        }
        projection = null;
    }

    /** V-58：只關左邊大字幕（下方外文放大照常），下方框改從畫面最左邊排起 */
    void hideLeft(View web) {
        view.setVisibility(View.GONE);
        lastPw = 0;
        setLeftMargin(web, 0);
    }

    /** 隱藏放大框，直播畫面恢復全屏 */
    void hide(View web) {
        view.setVisibility(View.GONE);
        hideEn();
        setLeftMargin(web, 0);
    }

    /**
     * s = 放大倍數，x0 = 字幕在影片中的左邊位置，w = 框的寬度，y0 = 上方裁掉多少
     * （都是「影片寬 / 高」的比例，跟雙播放器模式的設定共用）
     */
    void layout(View web, float s, float x0, float w, float y0) {
        int pw = Math.max(1, Math.round(w * s * W));
        lastPw = pw;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) view.getLayoutParams();
        lp.width = pw;
        view.setLayoutParams(lp);
        view.setVisibility(View.VISIBLE);
        setLeftMargin(web, 0);   // 直播畫面全屏，不縮小

        // 全屏直播畫面，保持 16:9 置中
        float vw = W;
        float vh = Math.min(H, vw * 9f / 16f);
        float oy = (H - vh) / 2f;
        float sx = x0 * vw;
        float sy = oy + y0 * vh;

        lastS = s;
        lastSx = sx;
        lastSy = sy;
        lastPwM = pw;
        applyLeftMatrix();
        // 保險：排版完成後再確認一次畫布大小
        view.post(new Runnable() {
            @Override
            public void run() {
                SurfaceTexture st = view.getSurfaceTexture();
                if (st != null) {
                    try {
                        st.setDefaultBufferSize(W, H);
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }

    private static void setLeftMargin(View web, int px) {
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) web.getLayoutParams();
        if (lp.leftMargin != px) {
            lp.leftMargin = px;
            web.setLayoutParams(lp);
        }
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
        tryCreateDisplay();
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
        // 框的寬度一改，TextureView 會把畫布縮成框的大小，截到的整個畫面就被擠扁、
        // 對不到字幕（看起來像沒有字）。這裡把畫布改回整個畫面的大小。
        try {
            st.setDefaultBufferSize(W, H);
        } catch (Exception ignored) {
        }
    }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
        try {
            if (display != null) display.release();
        } catch (Exception ignored) {
        }
        display = null;
        return true;
    }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture st) {
    }
}
