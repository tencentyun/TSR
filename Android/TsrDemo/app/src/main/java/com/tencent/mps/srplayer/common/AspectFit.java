package com.tencent.mps.srplayer.common;

import android.opengl.GLES20;
import android.view.View;
import android.view.ViewGroup;

/**
 * 视频按宽高比居中显示（aspect-fit）的共用计算，各 Demo 统一走这里，避免同一套公式多处漂移：
 * <ul>
 *   <li>{@link #applyCenteredViewport}：GL 线程里直接设置 viewport，适用于自管视口的渲染循环；</li>
 *   <li>{@link #layoutToView} / {@link #layoutToParent}：调整 SurfaceView / GLSurfaceView 的布局尺寸，
 *       让显示区域本身按视频比例居中，四周留黑边，不拉伸。</li>
 * </ul>
 */
public final class AspectFit {

    private AspectFit() {
    }

    /** GL 线程调用：按视频宽高比在 view 内居中设置 viewport。尺寸非法时保持现状。 */
    public static void applyCenteredViewport(int videoWidth, int videoHeight,
            int viewWidth, int viewHeight) {
        if (videoWidth <= 0 || videoHeight <= 0 || viewWidth <= 0 || viewHeight <= 0) {
            return;
        }
        float videoRatio = (float) videoWidth / videoHeight;
        float viewRatio = (float) viewWidth / viewHeight;
        int drawW, drawH;
        if (viewRatio > videoRatio) {
            drawH = viewHeight;
            drawW = (int) (viewHeight * videoRatio);
        } else {
            drawW = viewWidth;
            drawH = (int) (viewWidth / videoRatio);
        }
        GLES20.glViewport((viewWidth - drawW) / 2, (viewHeight - drawH) / 2, drawW, drawH);
    }

    /** 主线程调用：按 view 自身当前尺寸，把它的布局调整为视频宽高比。 */
    public static void layoutToView(View view, int videoWidth, int videoHeight) {
        if (view == null) {
            return;
        }
        layout(view, view.getWidth(), view.getHeight(), videoWidth, videoHeight);
    }

    /** 主线程调用：按父容器尺寸，把 view 的布局调整为视频宽高比并尽量铺满父容器。 */
    public static void layoutToParent(View view, int videoWidth, int videoHeight) {
        if (view == null) {
            return;
        }
        ViewGroup parent = (ViewGroup) view.getParent();
        int width = parent != null ? parent.getWidth() : 0;
        int height = parent != null ? parent.getHeight() : 0;
        layout(view, width, height, videoWidth, videoHeight);
    }

    private static void layout(View view, int availableWidth, int availableHeight,
            int videoWidth, int videoHeight) {
        if (availableWidth <= 0 || availableHeight <= 0 || videoWidth <= 0 || videoHeight <= 0) {
            return;
        }
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp == null) {
            return;
        }
        float videoRatio = (float) videoWidth / videoHeight;
        float viewRatio = (float) availableWidth / availableHeight;
        if (viewRatio > videoRatio) {
            lp.width = (int) (availableHeight * videoRatio);
            lp.height = availableHeight;
        } else {
            lp.width = availableWidth;
            lp.height = (int) (availableWidth / videoRatio);
        }
        view.setLayoutParams(lp);
        view.requestLayout();
    }
}
