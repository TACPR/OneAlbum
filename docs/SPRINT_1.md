# Sprint 1 · Graph Demo 验收记录

目标是用项目自身的 Microsoft Entra 应用，验证个人 OneDrive 登录及双设备跨端读取。各项证据按 [实施方案](DEVELOPMENT_PLAN.md) 的 Sprint 1 检查点归档。

## 开源参考

- **Microsoft MSAL Android 示例（MIT）**　参考单账号模式、静默获取令牌和前台重新登录。使用项目独立注册的客户端 ID 和签名回调。[实现](https://github.com/Azure-Samples/ms-identity-android-java/blob/35dbcff3234eeaa4835c62a2260a040e4fcdb519/app/src/main/java/com/azuresamples/msalandroidapp/SingleAccountModeFragment.java) · [许可证](https://github.com/Azure-Samples/ms-identity-android-java/blob/35dbcff3234eeaa4835c62a2260a040e4fcdb519/LICENSE.md)
- **rclone OneDrive（MIT）**　参考按服务端原值跟随分页、目录创建冲突处理，以及后续分片续传时按服务端进度对账。[实现](https://github.com/rclone/rclone/blob/ef60470c51e7256375de14f0cf7276f2b32e230a/backend/onedrive/onedrive.go) · [许可证](https://github.com/rclone/rclone/blob/ef60470c51e7256375de14f0cf7276f2b32e230a/COPYING)
- **Gallery（Apache-2.0）和 Aves（BSD-3-Clause）**　后续扫描阶段参考媒体卷 URI、MediaStore Flow 和 ContentObserver 生命周期。系统变更通知触发复查，存在性以最新授权范围内的查询结果为准。[Gallery 实现](https://github.com/IacobIonut01/Gallery/blob/9d2e99d00c0c029329d87a9a7b9384f2024d1603/app/core/data/src/androidMain/kotlin/com/dot/gallery/data/mediastore/MediaQuery.kt) · [Gallery 许可证](https://github.com/IacobIonut01/Gallery/blob/9d2e99d00c0c029329d87a9a7b9384f2024d1603/LICENSE) · [Aves 实现](https://github.com/deckerst/aves/blob/0cade82cb738631a13eafcacdca2a7d3feed86ee/android/app/src/main/kotlin/deckers/thibault/aves/channel/streams/platformtodart/MediaStoreChangeStreamHandler.kt) · [Aves 许可证](https://github.com/deckerst/aves/blob/0cade82cb738631a13eafcacdca2a7d3feed86ee/LICENSE)

## 真实服务验收依赖

- 已在用户登录的 Entra 管理中心核对 OneAlbum 注册。注册支持个人 Microsoft 账号，包含 `Files.ReadWrite` 委托权限，已有 `com.onealbum.app` 的本机调试证书回调。Demo 使用本机配置覆盖包名以复用这个回调。Android 15 模拟器已打开 Microsoft 前台登录，回调 URI 可由 Android 解析。真实授权、回跳与 Graph 读写仍待设备上的账号登录。[Android 平台配置](https://learn.microsoft.com/en-us/entra/identity-platform/scenario-mobile-app-registration)
- 当前连接一台 Android 13 真机。已创建并启动 Android 15 模拟器，可用于基础兼容性和补充验证。双真机验收需要再连接一台 Android 设备。
- 已按当前分发证书在 Entra 注册 Android 回调，并在 Android 16 模拟器确认 URI 能解析到 MSAL 接收组件。真实身份验证、回跳和授权仍需在安装签名包的设备上完成。走 Google Play App Signing 时使用 Play 的应用签名证书。[Android 签名](https://developer.android.com/studio/publish/app-signing)

## 真实服务复测步骤

1. 当前配置使用已注册的 `com.onealbum.app` 和匹配的调试证书。换用另一包名或签名时，在 Entra 登记对应的 Android 回调。
2. 按 [Graph Demo 运行说明](../graph-demo/README.md) 配置 `graph-demo/graph-demo.properties` 并重建。在专用测试设备安装，使用同一个开通了 OneDrive 的个人测试账号完成前台登录与同意。设备已有 OneAlbum 时请确认要测试的 APK，Demo 使用同一标识会与历史应用冲突。
3. A 读取 Drive 并重复建目录。重启后 UUID 和目录 ID 应复用。A 上传内置样图，查询独立回读的 DriveItem 元数据，保存脱敏的 ID 和源图 SHA-256。
4. B 用自己的 UUID 初始化，枚举 A 的目录并选中同一 DriveItem。验证缩略图显示和下载 SHA-256。复查 B 对 A 的目录只有读取请求。
5. 验证登录取消、需要重新登录以及静默取令牌的恢复路径。归档两台设备的 Android 版本、构建及实际结果。两端主流程通过后结项，开始定稿正式媒体 schema。
