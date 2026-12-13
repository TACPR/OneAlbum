# OneAlbum 0.5.0-rc.1

[简体中文](#简体中文)

Android 10 and later · Version code 9

## Changes

- English and Simplified Chinese interfaces follow the Android language setting, including dates and cloud status messages.
- Back up to per-installation OneDrive directories and browse current, other-device and legacy sources in a combined timeline.
- Resume interrupted uploads from server-reported ranges and retain queued offline downloads across app restarts.
- Build the OneDrive index with resumable root Delta pagination, and use the completed cursor for subsequent refreshes.
- Verify the remote original before offering to remove the local copy. Android 11 and later support batch cleanup with system confirmation.

## Verified

- Signed builds completed Microsoft sign-in and original uploads on Android 16. Cross-device downloads of a synthetic photo and video on Android 15 matched the source SHA-256 hashes.
- On Android 15, a real OneDrive index resumed after timeout and completed after 397 pages. A subsequent refresh used the saved cursor, read one page and retained 13 indexed media items.
- On Android 16, declining batch cleanup preserved both synthetic photos byte for byte. Confirming cleanup removed both local originals, kept the unselected local file, and both photos could be downloaded from OneDrive with matching SHA-256 hashes.
- Android 10 passed cold launch, media permission and local-photo browsing checks. Four Room migration tests passed on Android 10.

## Pending

End-to-end Android 10 cleanup authorization, real-network interruption and Range resumption, reconciliation after remote changes, and physical-device validation remain pending. [Validation details](RELEASE_VALIDATION.md) · [Open issues](OPEN_ISSUES.md)

If Gradle fails to load test classes from a Windows checkout containing non-ASCII characters, run the wrapper from an ASCII drive mapping created with `subst`.

## 简体中文

Android 10 及以上 · 版本代码 9

### 功能变更

- 界面支持英文和简体中文，日期和云端状态随 Android 语言设置显示。
- 按安装实例分别存放 OneDrive 备份，在合并时间线浏览当前设备、其他设备和旧版备份。
- 上传中断后依据服务端报告的范围续传。离线下载队列在应用重启后保留。
- OneDrive 根级 Delta 支持从分页检查点恢复。索引建成后，刷新可沿用已保存的游标。
- 清理设备副本前核验 OneDrive 原件。Android 11 及以上可通过系统确认批量清理。

### 已验证

- Android 16 签名构建通过 Microsoft 登录和原文件上传。Android 15 跨设备下载合成照片和视频，两份文件的 SHA-256 均与源文件一致。
- Android 15 在真实 OneDrive 上跨超时恢复索引，共读取 397 页。随后使用已保存的游标刷新，仅读取一页，索引仍包含 13 项媒体。
- Android 16 批量清理时拒绝授权，两份合成照片的 SHA-256 保持一致。确认后只清除了选中的两份本地原件，未选中文件仍在。两张照片均可从 OneDrive 重新下载，SHA-256 与源文件一致。
- Android 10 通过冷启动、媒体权限和本地照片浏览检查，4 项 Room 数据迁移测试通过。

### 待验证

Android 10 清理授权端到端流程、真实断网后的传输和 Range 续传、云端改动后的索引对账，以及物理设备验收。[验收记录](RELEASE_VALIDATION.md) · [待验证事项](OPEN_ISSUES.md)

若 Windows 检出目录含非 ASCII 字符，导致 Gradle 无法加载测试类，可用 `subst` 映射至 ASCII 盘符后，从该盘符运行 Wrapper。
