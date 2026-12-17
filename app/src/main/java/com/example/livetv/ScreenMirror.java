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
 * 参考 V10.exe 的做法：截取电视画面上「繁体字幕那一块」，放大显示在左边。
 * 只播一路直播，所以字幕跟画面永远同步，也比较省网络和内存。
 *
 * 版面：直播画面保持全屏，放大框盖在最左边的空白处（跟 V10.exe 一样），
 * 只要放大框的宽度不超过字幕的位置，就不会出现「镜中镜」。
 */
public class ScreenMirror implements TextureView.SurfaceTextureListener {

    private final Activity act;
    private final TextureView view;
    private final int W, H, dpi;
    private MediaProjection projection;
    private VirtualDisplay display;
    private Surface surface;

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
    }

    /** 抗蓝光滤镜要放在放大框下面，免得框里的字被染两次色 */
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

    /** 隐藏放大框，直播画面恢复全屏 */
    void hide(View web) {
        view.setVisibility(View.GONE);
        setLeftMargin(web, 0);
    }

    /**
     * s = 放大倍数，x0 = 字幕在影片中的左边位置，w = 框的宽度，y0 = 上方裁掉多少
     * （都是「影片宽 / 高」的比例，跟双播放器模式的设定共用）
     */
    void layout(View web, float s, float x0, float w, float y0) {
        int pw = Math.max(1, Math.round(w * s * W));
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) view.getLayoutParams();
        lp.width = pw;
        view.setLayoutParams(lp);
        view.setVisibility(View.VISIBLE);
        setLeftMargin(web, 0);   // 直播画面全屏，不缩小

        // 全屏直播画面，保持 16:9 置中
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
        // 保险：排版完成后再确认一次画布大小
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
        // 框的宽度一改，TextureView 会把画布缩成框的大小，截到的整个画面就被挤扁、
        // 对不到字幕（看起来像没有字）。这里把画布改回整个画面的大小。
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
