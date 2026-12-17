package com.tencent.mps.srplayer.common;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import com.tencent.mps.srplayer.BuildConfig;
import com.tencent.mps.tie.api.TieBufferEnhancer;
import com.tencent.mps.tie.api.TieBufferEnhancer.InitResult;
import com.tencent.mps.tie.api.TieSdk;
import com.tencent.mps.tie.api.TieSdk.LicenseStatus;
import com.tencent.mps.tie.api.TieSdk.Config;

/**
 * TsrSdk 鉴权辅助类。
 * <p>Demo 在 Application 阶段集中调用 {@link TieSdk#init}，并把鉴权结果缓存为可查询状态；
 * 各播放页面进入前只需要读取 {@link #isInit()}，避免在每个 Activity 中重复编写鉴权样板代码。</p>
 *
 * <p>{@link TieSdk.LicenseCallback} 的回调线程不固定（native 线程或 init 调用线程），
 * 因此本类只写 volatile 字段；需要刷新 UI 的调用方通过 {@link #setStatusListener} 拿到主线程回调。</p>
 */
public class TieSdkHelper {

    private static final String TAG = "TieSdkHelper";
    private static final TieSdkHelper INSTANCE = new TieSdkHelper();

    /** null 表示尚未收到鉴权结果，true 表示 license 可用，false 表示鉴权失败或 SDK 初始化异常。 */
    private volatile Boolean isInit;

    /** 最近一次收到的鉴权状态；尚未收到回调时为 null。排查鉴权问题时应携带该值。 */
    private volatile LicenseStatus mLicenseStatus;

    /** 鉴权状态监听，仅保留最后一次设置；回调已切到主线程。 */
    private volatile StatusListener mStatusListener;

    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    /** 鉴权状态监听：在主线程回调，便于直接刷新 UI。 */
    public interface StatusListener {
        void onLicenseStatus(LicenseStatus status);
    }

    private TieSdkHelper() {
    }

    public static TieSdkHelper getInstance() {
        return INSTANCE;
    }

    /**
     * 判断 {@link TieBufferEnhancer#init} 的结果是否允许在本 Demo 中启用增强。
     *
     * <p>只看 {@link InitResult#CODE_OK}，与其他入口（Texture / Surface / Pass）保持一致：
     * 演示场景下"能增强但掉帧"优于"完全不能增强"，预估耗时通过 {@link #describeInferMs(int)}
     * 展示在状态栏，由观看者自行判断，不做任何性能门控或提示。</p>
     *
     * @param result TieBufferEnhancer.init 返回值；为 null 时返回 false。
     */
    public static boolean isTieInitReady(InitResult result) {
        return result != null && result.code == InitResult.CODE_OK;
    }

    /**
     * 把 init 回传的 {@code inferMs} 转成状态栏文案：小于等于 0 表示未知（例如幂等 init 未重新预热、
     * 没有新的耗时估值），其余情况原样展示毫秒数。
     */
    public static String describeInferMs(int inferMs) {
        return inferMs <= 0 ? "infer=未知" : "infer=" + inferMs + "ms";
    }

    /**
     * 获取 TieSdk 鉴权状态。
     *
     * @return null 表示尚未收到鉴权结果，true 表示可用，false 表示不可用
     */
    public Boolean isInit() {
        return isInit;
    }

    /**
     * 获取最近一次收到的鉴权状态，用于诊断展示与问题反馈。
     *
     * @return 鉴权状态；尚未收到回调时为 null
     */
    public LicenseStatus getLicenseStatus() {
        return mLicenseStatus;
    }

    /**
     * 注册鉴权状态监听（主线程回调），仅保留最后一次设置；传 null 取消。
     * <p>注册时不会补发历史状态，调用方应同时读取 {@link #getLicenseStatus()} 初始化 UI。</p>
     */
    public void setStatusListener(StatusListener listener) {
        mStatusListener = listener;
    }

    /**
     * 初始化 TieSdk 在线鉴权。鉴权结果通过回调写回 {@link #isInit()} 状态。
     *
     * @param context 应用上下文，内部会自动取 ApplicationContext
     */
    public void init(Context context) {
        TieSdk.LicenseCallback callback = status -> {
            mLicenseStatus = status;
            if (status == LicenseStatus.AVAILABLE) {
                Log.i(TAG, "TieSdk LicenseVerify success");
                isInit = Boolean.TRUE;
            } else {
                Log.e(TAG, "TieSdk LicenseVerify fail: " + status + " (code=" + status.getCode() + ")");
                isInit = Boolean.FALSE;
            }
            final StatusListener listener = mStatusListener;
            if (listener != null) {
                mMainHandler.post(() -> listener.onLicenseStatus(status));
            }
        };
        Config config = new Config(BuildConfig.APP_ID, BuildConfig.AUTH_ID, Log::println, callback);
        TieSdk.getInstance().init(context.getApplicationContext(), config);
    }
}