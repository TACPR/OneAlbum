# OneDrive Graph Demo

独立 Android Studio 工程。包名为 `dev.photolibrary.graphdemo`，最低 Android 10（API 29），编译和目标 SDK 36。使用 JDK 17、Gradle Wrapper 8.13、AGP 8.13.2、Kotlin 2.2.20 和 MSAL 8.4.1。

## 本地运行

在本目录执行，Android Studio 也可以直接打开本目录。

```powershell
.\gradlew.bat assembleDebug testDebugUnitTest lintDebug
adb devices
adb -s emulator-5574 install -r app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5574 shell am start -W -n dev.photolibrary.graphdemo/.MainActivity
```

Windows 下如果工作区路径包含中文，Gradle 8.13 的 JDK 17 测试进程可能报 `ClassNotFoundException`。本工作区使用空闲盘符映射后通过了三项检查。在 `graph-demo/` 下运行，`Q:` 应为空闲盘符。

```powershell
subst Q: (Get-Location).Path
if ($LASTEXITCODE -ne 0) { throw 'Drive mapping failed' }
Push-Location 'Q:\'
try {
    .\gradlew.bat clean assembleDebug testDebugUnitTest lintDebug
    if ($LASTEXITCODE -ne 0) { throw 'Gradle verification failed' }
} finally {
    Pop-Location
    subst Q: /D
}
```

在首页按「运行本地 Worker」。完成次数由 Room 的 Flow 更新。强制停止后重新打开，确认 UUID 和完成次数仍相同。Gradle 单测在两个本地 MockWebServer 端口验证 Graph 和媒体下载请求，包含模拟双设备和合成 JPEG。报告位于 `app/build/reports/tests/testDebugUnitTest/` 和 `app/build/reports/lint-results-debug.html`。

## 启用真实个人 OneDrive

1. 按上面的命令构建 Debug APK。用 SDK Build Tools 的 `apksigner` 从 APK 取得实际证书 SHA-1 的原始 Base64。
2. 在 Microsoft Entra 注册支持个人 Microsoft 账号的应用，添加 Android 平台，填入包名 `dev.photolibrary.graphdemo` 和刚取得的签名哈希。配置 Microsoft Graph 委托权限 `Files.ReadWrite`。Android 使用公共客户端。
3. 将 `graph-demo.properties.example` 复制为 `graph-demo.properties`。填入 Entra 的应用程序（客户端）ID 和原始 Base64 签名哈希，再构建 APK。该文件已加入 Git 忽略。复用已有 Android 注册时，可选填 `msal.applicationId` 为该注册的包名。安装前用 `adb -s <设备> shell pm list packages -u <包名>` 确认设备中没有同包名应用。换签名时需更新 Entra 平台配置并重新构建。
4. 使用开通 OneDrive 的个人测试账号登录。在 A 上读取 Drive，重复初始化本机目录，再上传内置 JPEG。进入「浏览设备」，选本机和刚上传的文件，获取缩略图和原图，核对 SHA-256。在 B 上使用同一账号和自身 UUID 初始化，浏览 A 的设备目录，选中同一图片并核对源图 SHA-256。界面展示部分 ID、HTTP 状态和耗时。
5. 在真实账号上补测登录取消、进程重启后的静默令牌获取以及需要重新交互授权的情形。

```powershell
$certInfo = & "$env:ANDROID_HOME\build-tools\36.0.0\apksigner.bat" verify --print-certs app/build/outputs/apk/debug/app-debug.apk
if ($LASTEXITCODE -ne 0) { throw 'APK certificate verification failed' }
$sha1 = [regex]::Match(($certInfo -join "`n"), '(?mi)^Signer #1 certificate SHA-1 digest: ([a-f0-9]{40})$').Groups[1].Value
if (!$sha1) { throw 'APK signer SHA-1 not found' }
[Convert]::ToBase64String([Convert]::FromHexString($sha1))
```

上传请求锚定已确认 Drive 的 `/drives/{drive-id}/root:/PhotoLibrary/Devices/{uuid}/{filename}:/content`，独立回读按初始化得到的设备目录 ID 检查父目录。如果另一端在初始化和 PUT 之间把目录移动并替换，PUT 仍可能落在替换后的目录，回读会判定归属校验失败。真实个人账号上仍需验证此路径以及目录创建的 `conflictBehavior=fail` 和 409 回读行为。

[Entra Android 平台配置](https://learn.microsoft.com/en-us/entra/identity-platform/scenario-mobile-app-registration) · [Graph DriveItem 路径寻址](https://learn.microsoft.com/en-us/graph/onedrive-addressing-driveitems) · [小文件上传](https://learn.microsoft.com/en-us/graph/api/driveitem-put-content?view=graph-rest-1.0)
