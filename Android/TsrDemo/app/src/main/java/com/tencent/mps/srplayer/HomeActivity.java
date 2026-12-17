package com.tencent.mps.srplayer;

import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.util.Log;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;

import com.tencent.mps.tie.api.TieBufferEnhancer.EnhancerType;
import com.tencent.mps.tie.api.TieSdk;
import com.tencent.mps.tie.api.TieSdk.LicenseStatus;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import com.tencent.mps.srplayer.demo.bytebuffer.ByteBufferActivity;
import com.tencent.mps.srplayer.demo.bytebuffer.ByteBufferBaseActivity;
import com.tencent.mps.srplayer.demo.bytebuffer.ByteBufferSrActivity;
import com.tencent.mps.srplayer.demo.surface.TieSurfaceActivity;
import com.tencent.mps.srplayer.demo.texture.TextureOesActivity;
import com.tencent.mps.srplayer.demo.texture.TextureOutputActivity;
import com.tencent.mps.srplayer.demo.texture.Texture2dActivity;
import com.tencent.mps.srplayer.common.TieSdkHelper;
import com.tencent.mps.srplayer.common.AssetsFileCopier;

/**
 * 应用首页：集中展示客户集成 TsrSdk 时最常参考的几条链路。
 */
public class HomeActivity extends AppCompatActivity {

    private static final String TAG = "HomeActivity";

    /**
     * 启动子 Activity 时通过 Intent 携带的视频文件名（仅文件名，不含路径）。
     * 子 Activity 据此在 {@code getExternalFilesDir(null)/video/} 下拼出完整路径。
     * <p>仅在选择 APK 内置视频时携带；选择本地相册视频时使用 {@link #EXTRA_VIDEO_URI}。</p>
     */
    public static final String EXTRA_VIDEO_FILE_NAME = "extra_video_file_name";

    /**
     * 启动子 Activity 时通过 Intent 携带的本地视频 URI（{@link Uri#toString()}）。
     * <p>该 extra 存在时优先生效，子 Activity 使用 {@code MediaExtractor.setDataSource(Context, Uri, null)}
     * 或 {@code MediaPlayer.setDataSource(Context, Uri)} 打开。</p>
     */
    public static final String EXTRA_VIDEO_URI = "extra_video_uri";

    /**
     * 启动子 Activity 时携带的可读名称，仅用于日志与性能记录展示。
     * <p>本地视频会传 SAF 解析出的 displayName；内置视频会传文件名。</p>
     */
    public static final String EXTRA_VIDEO_DISPLAY_NAME = "extra_video_display_name";

    /**
     * Demo 需要的 assets 视频文件，由 {@link #scanVideoAssets()} 在 {@link #onCreate} 中扫描
     * assets/video 目录下的所有 .mp4 文件自动填充，无需手动维护。
     * <p>各子 Activity 只需根据文件名从 {@code getExternalFilesDir(null)/video/} 拼路径读取。</p>
     */
    private String[] mVideoAssets = new String[0];

    /** 当前选中的内置视频文件名（会话内有效）。仅当 {@link #mLocalVideoUri} 为 null 时生效。 */
    private String mSelectedVideoFileName = "";

    /** 当前选中的本地相册视频 URI。为 null 时表示使用内置视频。 */
    private Uri mLocalVideoUri = null;

    /** 本地视频的可读名称，解析不出时为“本地视频”。 */
    private String mLocalVideoDisplayName = "";

    private TextView mTvCurrentVideo;

    /** 首页底部的 SDK 版本与鉴权状态展示。 */
    private TextView mTvSdkInfo;

    /** 内置视频的后台拷贝线程：assets 视频共约 18MB，不能放在主线程阻塞首屏。 */
    private final ExecutorService mAssetCopyExecutor = Executors.newSingleThreadExecutor();

    /** 内置视频是否已全部拷贝完成；未完成前禁止进入内置视频 Demo。 */
    private volatile boolean mBuiltinVideosReady = false;

    /** 内置视频拷贝是否失败；失败后再次点击入口会重试拷贝，避免卡在"准备中"。 */
    private volatile boolean mBuiltinCopyFailed = false;

    /** SAF 视频选择器，返回的 Uri 赋给 {@link #mLocalVideoUri}。 */
    private final ActivityResultLauncher<String[]> mPickVideoLauncher = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(), this::onLocalVideoPicked);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_home);

        // 扫描 assets 目录下所有 .mp4 文件，填充视频列表
        scanVideoAssets();

        // 默认选择第一个视频文件
        if (mVideoAssets.length > 0) {
            mSelectedVideoFileName = mVideoAssets[0];
        }

        // 后台拷贝所有 demo mp4 到应用外部存储（拷贝器内部幂等：已存在且长度一致则跳过）。
        // 拷贝完成前由 ensureVideoSourceReady() 拦住内置视频入口，避免子 Activity 读到半截文件。
        copyBuiltinVideosAsync();
        setupVideoSpinner();
        setupLocalVideoPicker();

        mTvSdkInfo = findViewById(R.id.tv_sdk_info);
        refreshSdkInfoText();
        // 鉴权结果可能晚于首页创建，注册监听以便状态变化时刷新展示。
        TieSdkHelper.getInstance().setStatusListener(status -> refreshSdkInfoText());

        findViewById(R.id.base_activity).setOnClickListener(
                v -> launchIfSdkReady(ByteBufferBaseActivity.class));
        findViewById(R.id.profile_activity).setOnClickListener(
                v -> launchIfSdkReady(ByteBufferActivity.class));
        findViewById(R.id.oes_activity).setOnClickListener(
                v -> launchIfSdkReady(TextureOesActivity.class));
        findViewById(R.id.oes_output_activity).setOnClickListener(
                v -> launchIfSdkReady(TextureOutputActivity.class));
        findViewById(R.id.texture2d_activity).setOnClickListener(
                v -> launchIfSdkReady(Texture2dActivity.class));
        findViewById(R.id.sr_activity).setOnClickListener(
                v -> launchIfSdkReady(ByteBufferSrActivity.class));
        // 两个入口共用 TieSurfaceActivity，仅通过 engine type 区分同尺寸增强 / 超分意图。
        findViewById(R.id.tie_surface_activity).setOnClickListener(
                v -> launchEnhanceSurface(EnhancerType.IE_Y));
        findViewById(R.id.tsr_surface_activity).setOnClickListener(
                v -> launchEnhanceSurface(EnhancerType.SR_Y));
    }

    /** 扫描 assets/video 目录下所有 .mp4 文件，填充 {@link #mVideoAssets}。 */
    private void scanVideoAssets() {
        try {
            String[] assets = getAssets().list("video");
            if (assets == null) {
                mVideoAssets = new String[0];
                return;
            }
            java.util.List<String> mp4List = new java.util.ArrayList<>();
            for (String name : assets) {
                if (name != null && name.toLowerCase().endsWith(".mp4")) {
                    mp4List.add(name);
                }
            }
            // AssetManager.list() 不保证顺序，排序后 Spinner 顺序与默认选中项才稳定可复现。
            java.util.Collections.sort(mp4List);
            mVideoAssets = mp4List.toArray(new String[0]);
            Log.i(TAG, "scanVideoAssets: 找到 " + mVideoAssets.length + " 个 mp4 文件");
        } catch (IOException e) {
            Log.e(TAG, "scanVideoAssets: 扫描 assets 目录失败", e);
            mVideoAssets = new String[0];
        }
    }

    /** 后台拷贝内置演示视频，全部完成后置位 {@link #mBuiltinVideosReady}。 */
    private void copyBuiltinVideosAsync() {
        final String[] assets = mVideoAssets.clone();
        if (assets.length == 0) {
            mBuiltinVideosReady = true;
            return;
        }
        mAssetCopyExecutor.execute(() -> {
            boolean allCopied = true;
            for (String assetName : assets) {
                File copied = AssetsFileCopier.copyAssetToExternalFilesDir(
                        getApplicationContext(), "video/" + assetName);
                if (copied == null) {
                    allCopied = false;
                    Log.e(TAG, "copy builtin video failed: " + assetName);
                }
            }
            mBuiltinVideosReady = allCopied;
            mBuiltinCopyFailed = !allCopied;
            Log.i(TAG, "builtin videos ready=" + allCopied);
        });
    }

    /** 刷新首页底部的 SDK 版本与鉴权状态。 */
    private void refreshSdkInfoText() {
        if (mTvSdkInfo == null) {
            return;
        }
        mTvSdkInfo.setText(buildSdkInfoText());
    }

    private String buildSdkInfoText() {
        LicenseStatus status = TieSdkHelper.getInstance().getLicenseStatus();
        String statusText = status == null ? "鉴权中…" : describeLicenseStatus(status);
        return "SDK：" + TieSdk.getInstance().getSdkVersion() + "\n鉴权：" + statusText;
    }

    /** 把鉴权状态翻译成带枚举名与数值码的文案，便于演示与问题反馈时直接定位。 */
    private static String describeLicenseStatus(LicenseStatus status) {
        return status.name() + "(" + status.getCode() + ") " + status;
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 鉴权回调可能发生在首页不可见期间，回到前台时按当前状态重新渲染。
        refreshSdkInfoText();
    }

    @Override
    protected void onDestroy() {
        TieSdkHelper.getInstance().setStatusListener(null);
        mAssetCopyExecutor.shutdown();
        super.onDestroy();
    }

    /** 初始化视频选择 Spinner，默认选中第一个视频文件。 */
    private void setupVideoSpinner() {
        Spinner spinner = findViewById(R.id.video_spinner);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_item, mVideoAssets);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);

        // 默认选中第一个视频
        spinner.setSelection(0);

        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                mSelectedVideoFileName = mVideoAssets[position];
                // 选择内置视频 → 会话里清除本地视频来源，后续 Demo 启动将走内置路径。
                mLocalVideoUri = null;
                mLocalVideoDisplayName = "";
                refreshCurrentVideoText();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
                // 保持当前选择不变
            }
        });
    }

    /** 初始化“选择本地视频”按钮与当前视频名称 TextView。 */
    private void setupLocalVideoPicker() {
        mTvCurrentVideo = findViewById(R.id.tv_current_video);
        Button btnPick = findViewById(R.id.btn_pick_local_video);
        btnPick.setOnClickListener(v -> {
            // SAF 视频选择器：仅限定 video/*，不需要额外 READ_EXTERNAL_STORAGE 权限
            mPickVideoLauncher.launch(new String[]{"video/*"});
        });
        refreshCurrentVideoText();
    }

    /**
     * SAF 返回的 Uri 回调。uri 为 null 表示用户取消选择，这种情况下保持当前选择不变。
     */
    private void onLocalVideoPicked(Uri uri) {
        if (uri == null) {
            Log.i(TAG, "local video pick canceled, keep current source");
            return;
        }
        // 1) 可读性校验：打开一次输入流立即关闭，及时发现不可用的 uri
        if (!isUriReadable(uri)) {
            Toast.makeText(this, "本地视频读取失败，请重新选择", Toast.LENGTH_LONG).show();
            return;
        }
        // 2) 尝试持久化读取权限（避免 Activity 重建后立即失效）。SAF 选择器返回的 Uri 本身
        // 在当前进程生命周期内已可读；持久化仅在部分提供者上生效，失败不影响当前会话。
        try {
            getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException e) {
            Log.w(TAG, "takePersistableUriPermission failed (当前会话仍可用): " + e.getMessage());
        }
        mLocalVideoUri = uri;
        mLocalVideoDisplayName = queryDisplayName(uri);
        Log.i(TAG, "local video picked: " + uri + ", displayName=" + mLocalVideoDisplayName);
        refreshCurrentVideoText();
    }

    /** 检查 uri 是否可读：打开一次 InputStream 立即关闭。 */
    private boolean isUriReadable(Uri uri) {
        try (InputStream is = getContentResolver().openInputStream(uri)) {
            return is != null;
        } catch (Throwable t) {
            Log.w(TAG, "isUriReadable() failed for " + uri + ": " + t.getMessage());
            return false;
        }
    }

    /** 从 ContentResolver 查询 displayName；拿不到时返回“本地视频”。 */
    private String queryDisplayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String name = c.getString(idx);
                    if (name != null && !name.isEmpty()) {
                        return name;
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "queryDisplayName failed: " + t.getMessage());
        }
        return "本地视频";
    }

    /** 同步刷新“当前视频”文本。 */
    private void refreshCurrentVideoText() {
        if (mTvCurrentVideo == null) {
            return;
        }
        String desc;
        if (mLocalVideoUri != null) {
            desc = "当前选择：本地 · " + mLocalVideoDisplayName;
        } else {
            desc = "当前选择：内置 · " + mSelectedVideoFileName;
        }
        mTvCurrentVideo.setText(desc);
    }

    /**
     * 校验当前视频来源，阻止在视频不可用时启动 Demo：
     * <ul>
     *     <li>本地 URI 不可读 → 提示并回退到内置视频；</li>
     *     <li>内置视频尚未拷贝完成或文件缺失 → 提示稍候重试。</li>
     * </ul>
     */
    private boolean ensureVideoSourceReady() {
        if (mLocalVideoUri != null && !isUriReadable(mLocalVideoUri)) {
            Toast.makeText(this, "视频不可用或权限已失效，请重新选择", Toast.LENGTH_LONG).show();
            // 重置到内置视频，避免后续 Demo 继续使用已失效的 Uri。
            mLocalVideoUri = null;
            mLocalVideoDisplayName = "";
            refreshCurrentVideoText();
            return false;
        }
        if (mLocalVideoUri == null) {
            if (!mBuiltinVideosReady) {
                if (mBuiltinCopyFailed) {
                    Toast.makeText(this, "内置视频拷贝失败，正在重试…", Toast.LENGTH_LONG).show();
                    copyBuiltinVideosAsync();
                } else {
                    Toast.makeText(this, "内置视频准备中，请稍候重试", Toast.LENGTH_SHORT).show();
                }
                return false;
            }
            File file = new File(getExternalFilesDir(null), "video/" + mSelectedVideoFileName);
            if (!file.exists()) {
                Toast.makeText(this, "内置视频不存在：" + mSelectedVideoFileName, Toast.LENGTH_LONG).show();
                return false;
            }
        }
        return true;
    }

    /**
     * 将当前视频来源填到 Intent 中：
     * <ul>
     *     <li>本地视频：{@link #EXTRA_VIDEO_URI} + {@link #EXTRA_VIDEO_DISPLAY_NAME}，同时 grant URI 读权限；</li>
     *     <li>内置视频：{@link #EXTRA_VIDEO_FILE_NAME} + {@link #EXTRA_VIDEO_DISPLAY_NAME}（名称与文件名一致）。</li>
     * </ul>
     */
    private void applyVideoSourceExtras(Intent intent) {
        if (mLocalVideoUri != null) {
            intent.putExtra(EXTRA_VIDEO_URI, mLocalVideoUri.toString());
            intent.putExtra(EXTRA_VIDEO_DISPLAY_NAME,
                    mLocalVideoDisplayName.isEmpty() ? "本地视频" : mLocalVideoDisplayName);
            // 为目标 Activity 授予这次会话内的读取权限（同进程本身已可读，此举对跨进程、
            // 以及部分 Provider 是必须的）。
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } else {
            intent.putExtra(EXTRA_VIDEO_FILE_NAME, mSelectedVideoFileName);
            intent.putExtra(EXTRA_VIDEO_DISPLAY_NAME, mSelectedVideoFileName);
        }
    }

    /**
     * 校验 TieSdk 鉴权状态，仅在鉴权成功后才进入依赖 SDK 的 Demo。
     *
     * @param target 目标 Activity Class
     */
    private void launchIfSdkReady(Class<?> target) {
        launchIfSdkReady(target, null);
    }

    /** 启动 EnhanceSurface demo，按 type 传入引擎类型 extra。 */
    private void launchEnhanceSurface(EnhancerType type) {
        launchIfSdkReady(TieSurfaceActivity.class, type);
    }

    /**
     * 通用 Demo 启动方法：校验 SDK 状态 + 视频源 + 填充 Intent。
     *
     * @param target    目标 Activity Class
     * @param enhancerType 处理意图（仅 TieSurfaceActivity 需要，其余传 null）
     */
    private void launchIfSdkReady(Class<?> target, EnhancerType enhancerType) {
        Boolean state = TieSdkHelper.getInstance().isInit();
        if (state == null) {
            Toast.makeText(this, "TsrSdk 正在初始化，请稍候...", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!state) {
            LicenseStatus status = TieSdkHelper.getInstance().getLicenseStatus();
            String detail = status == null ? "未收到鉴权结果" : describeLicenseStatus(status);
            Toast.makeText(this, "TsrSdk 鉴权未通过：" + detail
                    + "，请检查 APP_ID / AUTH_ID 配置", Toast.LENGTH_LONG).show();
            return;
        }
        if (!ensureVideoSourceReady()) {
            return;
        }
        Intent intent = new Intent(HomeActivity.this, target);
        applyVideoSourceExtras(intent);
        if (enhancerType != null) {
            intent.putExtra(TieSurfaceActivity.EXTRA_ENGINE_TYPE, enhancerType.name());
        }
        startActivity(intent);
    }
}