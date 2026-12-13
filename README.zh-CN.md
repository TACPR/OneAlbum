# OneAlbum

[English](README.md)

OneAlbum 是一款本地优先的 Android 相册，可把照片和视频原文件备份到自己的 OneDrive。应用直接连接 Microsoft Graph，无需自建服务器。

## 0.5.0-rc.1

- 按日期浏览本地照片和视频，搜索媒体、整理收藏集，并按目录控制显示和备份。
- 每次安装在 `/PhotoLibrary/Devices/` 下使用独立的备份目录。可查看当前设备、其他设备和受支持的旧版备份。
- 在同一时间线浏览本地与 OneDrive 媒体。可下载单个原文件或整本相册供离线查看。
- 核验对应的 OneDrive 原件后，可清理设备副本以释放空间。Android 10 每次处理一项，Android 11 及以上支持通过系统确认批量清理。清理仅删除设备副本，保留 OneDrive 原件。

[发布说明](docs/RELEASE_NOTES.md) · [候选版验收](docs/RELEASE_VALIDATION.md) · [项目文档](docs/README.md)

## 构建

使用 JDK 17、Android SDK Platform 36 和项目自带的 Gradle 8.13 Wrapper。最低支持 Android 10（API 29）。

```powershell
.\gradlew.bat assembleDebug testDebugUnitTest lintDebug
```

Debug APK 位于 `app/build/outputs/apk/debug/`。在已配置签名环境的 Windows 上运行 `pwsh -File scripts/build-signed.ps1`，构建并核对 `app/build/outputs/apk/release/` 下的签名 APK。分发密钥位于当前 Windows 用户的应用数据目录，口令由 Windows DPAPI 保护。

### 自定义构建的 OneDrive 登录

应用使用 Microsoft Entra 公共客户端、Android 包名 `com.onealbum.app` 和 Microsoft Graph 委托权限 `Files.ReadWrite`。Android 登录回调与包名和签名证书绑定。更换签名密钥时，先在 Entra 登记对应证书的 Base64 编码 SHA-1，再按匹配的回调配置构建。覆盖安装要求新 APK 与已安装版本使用相同的签名密钥。

使用自定义调试证书时，在 Entra 为包名 `com.onealbum.app` 注册该证书回调，并在执行 `assembleDebug` 前将环境变量 `ONEALBUM_DEBUG_SIGNING_HASH` 设为证书的 Base64 编码 SHA-1。

## 来源与许可证

交互和功能研究参考 ReFra、Fossify Gallery、Immich 和 Aves。照片手势使用 Telephoto，视频播放使用 AndroidX Media3。OneDrive 集成使用 Microsoft MSAL 和 Graph。OneAlbum 采用 GPL-3.0-or-later 许可证。[第三方声明](NOTICE.md) · [许可证](LICENSE)
