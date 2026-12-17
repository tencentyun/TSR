package com.tencent.mps.srplayer.demo.surface;

import android.content.Intent;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.ImageButton;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.ToggleButton;

import androidx.appcompat.app.AppCompatActivity;

import com.tencent.mps.srplayer.R;
import com.tencent.mps.srplayer.common.Fullscreen;
import com.tencent.mps.srplayer.common.AspectFit;
import com.tencent.mps.srplayer.common.PassTimingMeter;
import com.tencent.mps.srplayer.common.video.ColorSpaceUtil;
import com.tencent.mps.srplayer.common.video.VideoProbe;
import com.tencent.mps.srplayer.common.video.VideoSource;
import com.tencent.mps.tie.api.TieBufferEnhancer.EnhancerType;
import com.tencent.mps.tie.api.TieSdk;
import com.tencent.mps.tie.api.TieSurface;
import com.tencent.mps.tie.api.TieTextureEnhancer;

import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * <b>TieSurface 全自动增强管线 Demo</b>：演示 {@link TieSurface} 组件的使用方式。
 *
 * <p>串联：MediaPlayer 解码 → {@code TieSurface.getInputSurface()} 接收 → 自动增强 → SurfaceView 显示。</p>
 *
 * <p>通过 Intent extra {@link #EXTRA_ENGINE_TYPE} 选择处理意图（{@code "IE_Y"} 同尺寸增强 →
 * {@link EnhancerType#IE_Y}；{@code "SR_Y"} 超分 → {@link EnhancerType#SR_Y}），
 * 缺省同尺寸增强。超分意图下实际倍率由 SDK 自动决策。</p>
 */
public class TieSurfaceActivity extends AppCompatActivity {

    private static final String TAG = "EnhanceSurfacePathAct";

    /** Intent extra：引擎类型字符串，对应 {@link EnhancerType#name()}（"IE_Y" / "SR_Y"），仅用于区分处理意图。 */
    public static final String EXTRA_ENGINE_TYPE = "engine_type";

    /** 处理意图（由 extra 解析）。 */
    private EnhancerType mEnhancerType;
    private SurfaceView mSurfaceView;
    private ImageButton mBtnPlayPause;
    private TextView mTvStatus1, mTvStatus2;
    private ToggleButton mToggleEnhance;

    private MediaPlayer mMediaPlayer;
    private TieSurface mEnhanceSurface;

    /** 视频来源（本地 URI 或内置路径）。 */
    private VideoSource mVideoSource;

    private int mVideoWidth, mVideoHeight;
    private int mViewWidth, mViewHeight;
    private boolean mPlaying = false;
    /** 切后台前是否正在播放，用于 onResume 恢复播放。 */
    private boolean mWasPlayingBeforePause = false;

    /** 视频探测与 {@link TieSurface} 构造所在的后台单线程执行器：构造会阻塞等待内部 GL 资源，不能放主线程。 */
    private final ExecutorService mPipelineExecutor = Executors.newSingleThreadExecutor();
    /** 管线代次：surface 重建或 Activity 销毁时递增，用于丢弃过期的后台创建结果。 */
    private int mPipelineGeneration = 0;

    /** 当前初始化结果，由 InitCallback 回调设置；诊断路径仅用于状态展示。 */
    private volatile TieTextureEnhancer.InitResult mInitResult;

    /** 渲染性能仪表（fps + SDK 耗时，GL 线程写、UI 线程读）。 */
    private final PassTimingMeter mTimingMeter = new PassTimingMeter();

    private final Handler mUiHandler = new Handler(Looper.getMainLooper());
    private final Runnable mStatusTick = new Runnable() {
        @Override
        public void run() {
            // 性能指标由 GL 线程帧回调节流刷新 tvStatus1，这里只兜底刷新 tvStatus2（静态信息）
            refreshStatusText();
            mUiHandler.postDelayed(this, 1000L);
        }
    };

    // ============================================================
    // Activity 生命周期
    // ============================================================

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getSupportActionBar() != null) {
            getSupportActionBar().hide();
        }
        setContentView(R.layout.activity_enhance_surface_demo);
        Fullscreen.enable(this);

        // 解析引擎类型 extra → 处理意图 EnhancerType（缺省同尺寸增强；解析失败 finish）。
        // IE_Y → ENHANCE；SR_Y → SUPER_RESOLUTION（实际倍率由 EnhanceSurface/SDK 动态决策）。
        Intent intent = getIntent();
        String typeName = intent != null ? intent.getStringExtra(EXTRA_ENGINE_TYPE) : null;
        EnhancerType intentType;
        if (typeName == null || typeName.isEmpty()) {
            intentType = EnhancerType.IE_Y;
        } else {
            try {
                intentType = EnhancerType.valueOf(typeName);
            } catch (IllegalArgumentException e) {
                Toast.makeText(this, "不支持的增强模式：" + typeName, Toast.LENGTH_LONG).show();
                finish();
                return;
            }
        }
        mEnhancerType = intentType;
        Log.i(TAG, "engine type=" + mEnhancerType);

        // 视频来源解析：优先本地 URI，其次内置文件名
        mVideoSource = VideoSource.from(this);
        Log.i(TAG, "use video: " + mVideoSource.displayName);

        if (!mVideoSource.exists(this)) {
            Toast.makeText(this, "无法读取视频：" + mVideoSource.displayName, Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        initViews();
    }

    private void initViews() {
        mSurfaceView = findViewById(R.id.surfaceView);
        mBtnPlayPause = findViewById(R.id.btnPlayPause);
        mTvStatus1 = findViewById(R.id.tvStatus1);
        mTvStatus2 = findViewById(R.id.tvStatus2);

        mBtnPlayPause.setOnClickListener(v -> {
            if (mPlaying) {
                if (mMediaPlayer != null) mMediaPlayer.pause();
                mPlaying = false;
                mBtnPlayPause.setImageResource(android.R.drawable.ic_media_play);
                Log.i(TAG, "pause");
            } else {
                if (mMediaPlayer != null) mMediaPlayer.start();
                mPlaying = true;
                mBtnPlayPause.setImageResource(android.R.drawable.ic_media_pause);
                Log.i(TAG, "resume");
            }
        });
        mToggleEnhance = findViewById(R.id.toggleEnhance);
        mToggleEnhance.setVisibility(View.VISIBLE);
        // 按意图设置开关文案：处理意图用"增强"、超分意图用"超分"
        mToggleEnhance.setTextOn(mEnhancerType != EnhancerType.IE_Y ? "超分 开" : "增强 开");
        mToggleEnhance.setTextOff(mEnhancerType != EnhancerType.IE_Y ? "超分 关" : "增强 关");
        // ToggleButton 文案需要在 set/Off 后重新刷一次显示文本；初值与 SDK 默认一致（增强默认开启）
        mToggleEnhance.setChecked(true);
        mToggleEnhance.setOnCheckedChangeListener((btn, isChecked) -> {
            if (mEnhanceSurface != null) {
                mEnhanceSurface.setEnhanceEnabled(isChecked);
            }
            if (!isChecked) mTimingMeter.reset();
            refreshStatusText();
            Log.i(TAG, "toggleEnhance -> " + isChecked);
        });

        // SurfaceView 生命周期与 MediaPlayer / EnhanceSurface 绑定
        mSurfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                Log.i(TAG, "surfaceCreated");
                startPlay(holder);
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                mViewWidth = width;
                mViewHeight = height;
                Log.i(TAG, "surfaceChanged " + width + "x" + height);
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                Log.i(TAG, "surfaceDestroyed");
                if (mEnhanceSurface != null) {
                    mEnhanceSurface.setOutputSurface(null);
                }
            }
        });
    }

    @Override
    protected void onPause() {
        super.onPause();
        mWasPlayingBeforePause = mPlaying;
        // 暂停 MediaPlayer，避免退到后台后仍在解码、出声
        if (mPlaying && mMediaPlayer != null) {
            mMediaPlayer.pause();
            mPlaying = false;
        }
        if (mBtnPlayPause != null) {
            mBtnPlayPause.setImageResource(android.R.drawable.ic_media_play);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 若 SurfaceView 已重建，startPlay() 会重新创建播放器并自动起播，这里只处理未重建的情况
        if (mWasPlayingBeforePause && mMediaPlayer != null && !mPlaying) {
            mMediaPlayer.start();
            mPlaying = true;
            if (mBtnPlayPause != null) {
                mBtnPlayPause.setImageResource(android.R.drawable.ic_media_pause);
            }
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        Log.d(TAG, "onDestroy");
        teardownPipeline();
        // 后台创建任务若仍在执行，其结果会因代次不匹配被丢弃并释放，不会泄漏
        mPipelineExecutor.shutdown();
    }

    /**
     * 释放当前播放管线并复位状态。{@code surfaceCreated} 再次触发（前后台切换、窗口变化导致
     * SurfaceView 重建而 Activity 仍在）与 {@code onDestroy} 共用本方法：TieSurface 内部持有
     * GL 线程 / EGL / 增强器，MediaPlayer 持有解码器，重复创建而不释放会同时泄漏两者，
     * 旧实例的 {@code InitResult} 也会继续驱动开关与状态栏。
     */
    private void teardownPipeline() {
        mPipelineGeneration++;
        mUiHandler.removeCallbacks(mStatusTick);
        mInitResult = null;
        mPlaying = false;
        if (mToggleEnhance != null) {
            // 复位到 SDK 默认状态（增强默认开启），新一轮管线按此初值接入
            mToggleEnhance.setChecked(true);
            mToggleEnhance.setEnabled(false);
        }
        if (mMediaPlayer != null) {
            try {
                mMediaPlayer.setOnVideoSizeChangedListener(null);
                mMediaPlayer.setOnPreparedListener(null);
                mMediaPlayer.setOnErrorListener(null);
                mMediaPlayer.stop();
            } catch (IllegalStateException ignore) {
                // 未 prepare 完成时 stop() 会抛异常，直接进入 release
            }
            mMediaPlayer.release();
            mMediaPlayer = null;
        }
        if (mEnhanceSurface != null) {
            // 先摘掉回调再 release：避免旧实例的延迟回调覆盖新一轮管线状态
            mEnhanceSurface.setInitCallback(null);
            mEnhanceSurface.setOnFrameListener(null);
            mEnhanceSurface.release();
            mEnhanceSurface = null;
        }
    }

    // ============================================================
    // 播放启动：surfaceCreated 时调用
    // ============================================================

    private void startPlay(SurfaceHolder holder) {
        // surface 可能被重建而 Activity 仍在：先释放上一轮管线，再建新实例
        teardownPipeline();
        final int generation = ++mPipelineGeneration;
        final Surface outputSurface = holder.getSurface();
        mPipelineExecutor.execute(() -> {
            // 后台线程完成两步耗时操作：MediaExtractor 探测（I/O）与 TieSurface 构造
            // （构造会同步等待内部 GL 线程创建 EGL/OES/SurfaceTexture/inputSurface），都不放主线程。
            TieTextureEnhancer.ColorStandard colorStd = probeColorStandard();
            final TieSurface surface = new TieSurface(getApplicationContext(), mEnhancerType, colorStd);
            runOnUiThread(() -> {
                if (generation != mPipelineGeneration || isDestroyed()) {
                    // 等待期间 surface 已重建或 Activity 已销毁：直接释放，不接入旧管线
                    surface.release();
                    return;
                }
                setupPipelineOnMain(surface, outputSurface);
            });
        });
    }

    /** 后台线程：用 MediaExtractor 轻量探测颜色空间（不创建 codec），读不到时回退 BT601_LIMITED。 */
    private TieTextureEnhancer.ColorStandard probeColorStandard() {
        TieTextureEnhancer.ColorStandard colorStd = TieTextureEnhancer.ColorStandard.BT601_LIMITED;
        int probeW = 0, probeH = 0;
        try {
            VideoProbe.ColorInfo info = (mVideoSource != null && mVideoSource.isLocalUri())
                    ? VideoProbe.probe(this, mVideoSource.uri)
                    : VideoProbe.probe(mVideoSource.filePath);
            probeW = info.width;
            probeH = info.height;
            colorStd = ColorSpaceUtil.detectForSdk(info.colorRange, info.colorStandard, probeW);
        } catch (IOException | IllegalStateException e) {
            Log.w(TAG, "probe video color info failed, fallback to BT601_LIMITED", e);
        }
        Log.i(TAG, "video " + probeW + "x" + probeH + " colorStd=" + colorStd);
        return colorStd;
    }

    /** 主线程：把后台创建好的 {@link TieSurface} 接上输出 Surface 与 MediaPlayer。 */
    private void setupPipelineOnMain(TieSurface surface, Surface outputSurface) {
        mEnhanceSurface = surface;
        surface.setInitCallback(result -> {
            // InitResult 只属于产生它的实例：管线重建后旧实例的回调必须丢弃
            if (mEnhanceSurface != surface) {
                return;
            }
            mInitResult = result;
            String initLog = "api=TieSurface.init stage=init code=" + result.code
                    + " useNpu=" + result.useNpu
                    + " feedbackCode=" + result.feedbackCode
                    + " sdkVersion=" + TieSdk.getInstance().getSdkVersion()
                    + " msg=" + result.msg;
            if (canEnhance()) {
                Log.i(TAG, initLog);
                mToggleEnhance.setEnabled(true);
            } else {
                Log.w(TAG, initLog);
                Toast.makeText(TieSurfaceActivity.this,
                        "增强不可用：" + initFailureText(result.code)
                                + " (code=" + result.code + ", feedbackCode=" + result.feedbackCode
                                + ", path=" + pathText() + ")",
                        Toast.LENGTH_LONG).show();
                mToggleEnhance.setChecked(false);
                mToggleEnhance.setEnabled(false);
                if (mEnhanceSurface != null) {
                    mEnhanceSurface.setEnhanceEnabled(false);
                }
            }
            refreshStatusText();
        });
        // 帧处理回调（GL 线程）：记录帧 + SDK 耗时 + 路径，节流刷新 tvStatus1
        surface.setOnFrameListener(processMs -> {
            if (mEnhanceSurface != surface) {
                return;
            }
            mTimingMeter.recordFrame();
            if (processMs > 0) {
                mTimingMeter.recordMs(processMs);
            }
            if (mTimingMeter.shouldUpdateUi()) {
                final String text = buildPerfText();
                runOnUiThread(() -> {
                    if (mTvStatus1 != null && !isFinishing()) mTvStatus1.setText(text);
                });
            }
        });
        surface.setEnhanceEnabled(mToggleEnhance.isChecked());

        // 3) 设置 output Surface
        surface.setOutputSurface(outputSurface);

        // 4) 创建并启动 MediaPlayer：把它的输出 Surface 设为 EnhanceSurface 的 inputSurface
        mMediaPlayer = new MediaPlayer();
        try {
            if (mVideoSource != null && mVideoSource.isLocalUri()) {
                mMediaPlayer.setDataSource(this, mVideoSource.uri);
            } else {
                mMediaPlayer.setDataSource(mVideoSource.filePath);
            }
            mMediaPlayer.setSurface(surface.getInputSurface());
            mMediaPlayer.setLooping(true);
            mMediaPlayer.setOnVideoSizeChangedListener((mp, w, h) -> {
                Log.i(TAG, "OnVideoSizeChanged " + w + "x" + h);
                if (mVideoWidth != w || mVideoHeight != h) {
                    // 新尺寸必须等待对应实例重新 init，不能沿用旧结果和旧倍率
                    mInitResult = null;
                }
                mVideoWidth = w;
                mVideoHeight = h;
                adjustSurfaceViewSize(w, h);
                if (mEnhanceSurface != null) {
                    mEnhanceSurface.setInputSize(w, h);
                }
                refreshStatusText();
            });
            mMediaPlayer.setOnPreparedListener(mp -> {
                Log.i(TAG, "MediaPlayer onPrepared");
                mp.start();
                mPlaying = true;
                runOnUiThread(() -> mBtnPlayPause.setImageResource(android.R.drawable.ic_media_pause));
            });
            mMediaPlayer.setOnErrorListener((mp, what, extra) -> {
                Log.e(TAG, "MediaPlayer onError what=" + what + " extra=" + extra);
                runOnUiThread(() -> Toast.makeText(this,
                        "播放出错，请重试", Toast.LENGTH_LONG).show());
                return true;
            });
            mMediaPlayer.prepareAsync();
        } catch (IOException | IllegalStateException e) {
            Log.e(TAG, "MediaPlayer init failed", e);
            Toast.makeText(this, "MediaPlayer 初始化失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        // 启动周期状态刷新
        mUiHandler.removeCallbacks(mStatusTick);
        mUiHandler.post(mStatusTick);
    }

    // ============================================================
    // 视图与状态栏
    // ============================================================

    /**
     * 按视频纵横比把 SurfaceView 缩到合适大小。横屏时 layout_gravity=start 贴左，竖屏时居中。
     */
    private void adjustSurfaceViewSize(int videoWidth, int videoHeight) {
        AspectFit.layoutToView(mSurfaceView, videoWidth, videoHeight);
    }

    /** 把 init 首选路径翻译成状态栏上的简短人类可读文案。 */
    private String pathText() {
        if (mInitResult == null) return "init中";
        if (!canEnhance()) return "init失败";
        return mInitResult.useNpu ? "NPU ready" : "GPU ready";
    }

    /** 刷新 tvStatus2（静态信息）。 */
    private void refreshStatusText() {
        runOnUiThread(() -> {
            if (mTvStatus2 != null && !isFinishing()) mTvStatus2.setText(buildStaticText());
        });
    }

    /** tvStatus2：静态信息。init 失败（不支持/失败）时优先显示原因。 */
    private String buildStaticText() {
        String typeLabel;
        if (mEnhancerType == EnhancerType.IE_Y) {
            typeLabel = "IE_Y";
        } else {
            float upscale = getUpscale();
            typeLabel = (upscale > 0) ? ("SR_Y x" + upscale) : "SR_Y";
        }
        if (!canEnhance() && mInitResult != null) {
            return String.format(Locale.getDefault(),
                    "TieSurface[%s] | video=%dx%d | view=%dx%d | %s",
                    typeLabel, mVideoWidth, mVideoHeight, mViewWidth, mViewHeight, pathText());
        }
        return String.format(Locale.getDefault(),
                "TieSurface[%s] | video=%dx%d | view=%dx%d | engine=%s | enhance=%s",
                typeLabel, mVideoWidth, mVideoHeight, mViewWidth, mViewHeight,
                pathText(), mToggleEnhance.isChecked() ? "ON" : "OFF");
    }

    /** tvStatus1：动态性能指标（fps + SDK 耗时 + init 首选路径，四舍五入到整数）。 */
    private String buildPerfText() {
        String pathStr = mInitResult == null ? "—"
                : canEnhance() ? (mInitResult.useNpu ? "NPU" : "SHADER") : "NONE";
        return mTimingMeter.formatPerfText(pathStr);
    }

    // ============================================================
    // InitResult 派生辅助方法
    // ============================================================

    /** 当前是否可增强，只由 CODE_OK 决定；useNpu 不参与业务门控。 */
    private boolean canEnhance() {
        return mInitResult != null && mInitResult.code == TieTextureEnhancer.InitResult.CODE_OK;
    }

    /**
     * 把 {@code InitResult.code} 翻译成失败原因。只有 {@code CODE_UNSUPPORTED_SIZE} 才是分辨率不支持，
     * 其余失败（无增强能力 / 初始化失败）不能提示成"分辨率不支持"，否则会误导排查方向。
     */
    private static String initFailureText(int code) {
        switch (code) {
            case TieTextureEnhancer.InitResult.CODE_UNSUPPORTED_SIZE:
                return "当前分辨率不支持";
            case TieTextureEnhancer.InitResult.CODE_NO_ENHANCEMENT:
                return "NPU 与 SHADER 均不可用";
            case TieTextureEnhancer.InitResult.CODE_INIT_FAILED:
                return "初始化失败";
            default:
                return "初始化未成功";
        }
    }

    /** 获取当前增强倍率（outputWidth / videoWidth），尺寸无效时返回 0，不依赖诊断路径。 */
    private float getUpscale() {
        if (mInitResult == null) return 0;
        if (mVideoWidth <= 0 || mInitResult.outputWidth <= 0) return 0;
        return mInitResult.outputWidth * 1.0f / mVideoWidth;
    }
}
