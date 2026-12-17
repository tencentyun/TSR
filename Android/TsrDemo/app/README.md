# app：客户接入 Demo

`com.tencent.mps.srplayer`，演示 TsrSdk 各公开入口的接入方式。

## 主要目录

| 目录 | 说明 |
| --- | --- |
| [demo/surface/](src/main/java/com/tencent/mps/srplayer/demo/surface/) | `TieSurface` 封装：`MediaPlayer → TieSurface → SurfaceView`；不自行管理 GL 管线时的推荐起点 |
| [demo/bytebuffer/](src/main/java/com/tencent/mps/srplayer/demo/bytebuffer/) | CPU 可访问的 NV12：播放基线、Y 通道同尺寸增强与超分 |
| [demo/texture/](src/main/java/com/tencent/mps/srplayer/demo/texture/) | 已有 GL 渲染循环：OES 输入、Texture2D 输入、接管 SDK 输出纹理 |
| [common/](src/main/java/com/tencent/mps/srplayer/common/) | 鉴权、视频解码与调度、GL 渲染辅助 |
| [HomeActivity](src/main/java/com/tencent/mps/srplayer/HomeActivity.java)、[SRApplication](src/main/java/com/tencent/mps/srplayer/SRApplication.java) | 视频源与入口跳转；进程级鉴权初始化 |
| [assets/video/](src/main/assets/video/) | 内置演示视频，首页扫描后在后台线程拷贝到应用外部存储 |

## 示例边界

- 首页的 Surface 增强与超分共用 `TieSurfaceActivity`，只按处理意图区分；超分倍率由 SDK 决定。
- ByteBuffer 播放基线按钮在布局中为 `gone`，只能从 `ByteBufferBaseActivity` 源码读起。
- Texture 与 Surface 示例只以 `InitResult.code == CODE_OK` 判定增强可用：成功回调前及任何非成功结果后都保持原始画面通路，不调用 `process()`。init 回调参数保证非空，但回调可能不触发（init 编程错误同步抛出、release 取消待交付回调），因此用 `mInitResult == null` 表示尚未收到结果。
- 上述示例的初始化日志统一携带 `code/useNpu/feedbackCode/SDK 版本`，包括 NPU 失败但 SHADER 成功的结果。
- 内置视频由首页后台拷贝，全部完成前禁止进入内置视频 Demo；`AssetsFileCopier` 按 asset 长度判定是否复用旧文件，APK 内视频更新后会重新拷贝。
- 本地视频通过 SAF（`OpenDocument`，`video/*`）选取，无需申请存储权限；子 Activity 由 `VideoSource` 按 Intent extra 解析来源，`EXTRA_VIDEO_URI` 优先于 `EXTRA_VIDEO_FILE_NAME`。
- 首页底部展示 SDK 版本与最近一次 `LicenseStatus`（枚举名 + 数值码），鉴权失败时 Toast 携带同一状态，便于演示与问题反馈。
- Surface 示例在 `surfaceCreated` 再次触发（SurfaceView 重建而 Activity 仍在）时先释放上一轮 `TieSurface`/`MediaPlayer` 并清空旧结果，旧实例回调按实例身份丢弃；Texture 示例在 `onSurfaceCreated` 开头释放上一轮增强器与解码链路资源并复位 ready，再按新 EGL context 重新 init。
- Texture 示例不捕获 `TieTextureEnhancer.init` 的同步抛异常：按 SDK 口径它只会在编程错误（参数非法、无 EGL context、重复 init）时抛出，正确接入不会触发，示例让其在 GL 线程直接暴露。
- Surface 示例的视频探测与 `TieSurface` 构造在后台单线程执行（构造会阻塞等待内部 GL 资源），用管线代次丢弃过期创建结果；主线程只负责接 MediaPlayer 与 UI。
- 各播放页在 `onPause` 记录播放状态、`onResume` 续播，消除"EGL context 是否被系统回收"造成的设备间行为差异；Surface 页额外暂停 MediaPlayer，避免退后台后继续解码出声。
- ByteBuffer 与 Texture 示例统一 `RENDERMODE_WHEN_DIRTY`：播放由 `FrameScheduler` 按 PTS 驱动，暂停与切换增强开关时主动 `requestRender` 刷新，不用 `RENDERMODE_CONTINUOUSLY` 空转。
- 布局 aspect-fit 与 fps/耗时文案分别由 [common/AspectFit](src/main/java/com/tencent/mps/srplayer/common/AspectFit.java) 与 `PassTimingMeter.formatPerfText` 统一提供，避免同一套逻辑在多个 Activity 里漂移。
