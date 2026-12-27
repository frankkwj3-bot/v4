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
        enWanted = false;
        enView.setVisibility(View.GONE);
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
        boolean above = srcBottom > H - ph - margin * 2;
        lp.gravity = (above ? android.view.Gravity.TOP : android.view.Gravity.BOTTOM) | android.view.Gravity.LEFT;
        lp.topMargin = above ? Math.max(margin, Math.round(srcTop - ph - margin)) : 0;
        lp.bottomMargin = above ? 0 : margin;
        enView.setLayoutParams(lp);
        enView.setVisibility(View.VISIBLE);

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

        Matrix m = new Matrix();
        m.setScale(s * W / pw, s);
        m.postTranslate(-sx * s, -sy * s);
        view.setTransform(m);
        view.invalidate();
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
