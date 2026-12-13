# 系统架构

## 分层与依赖

- Presentation 使用 Kotlin、Jetpack Compose 和 MVVM。ViewModel 将用例和 Flow 转为 UI 状态，并接收用户操作。Coil 加载图片，Media3 播放视频。
- Domain 定义媒体、设备、任务、状态派生、用例和 Repository 接口。数据源替换时保持用例语义，Android 系统接口通过边界适配。
- Data 实现 Repository，协调 Room、MediaStore、SAF、MSAL、Graph、缓存和离线存储。使用 Kotlin Serialization 处理云端 JSON DTO。
- Coroutines 和 Flow 负责异步与响应式查询。Hilt 在应用入口组装依赖。Timber 输出经过脱敏的诊断信息。
- WorkManager 在系统约束允许时执行上传、下载和同步；Worker 读取持久化任务，经用例或 Repository 工作。Room 记录进度、失败原因和可续传证据。周期任务通常最短 15 分钟，实际调度受电量、网络和系统限制影响。

编译依赖方向为 `feature → domain`、`data → domain`、`worker → domain`，`app` 依赖各实现负责组装。`core` 放已有明确复用需求的通用基础设施。Compose 页面、ViewModel 和 Worker 均经业务接口访问数据，Graph DTO 和 Room Entity 留在数据边界。

## 目录规划

```text
/
├── HANDOVER.md
├── docs/                 # 当前已建立
├── graph-demo/           # Sprint 1，独立构建
├── app/                  # 正式应用入口、导航、Hilt 组装
├── core/                 # 通用错误、日志、时间和文件基础设施
├── data/                 # Repository 实现及 Graph、Room、媒体源适配
├── domain/               # 模型、用例、状态和 Repository 接口
├── feature/              # 登录、备份、浏览、离线、空间、设备与集合
├── worker/               # WorkManager 调度和执行
└── gradle/               # 正式应用构建基础设施
```

目录表达职责。按功能增长决定哪些目录需要成为独立 Gradle 模块。Demo 验证所得接口经验回填规格，正式应用无需依赖 Demo。

## OneDrive 布局与所有权

```text
OneDrive/
└── PhotoLibrary/
    ├── .app/
    │   ├── config/global.json
    │   ├── devices/{device_id}.json
    │   └── collections/{collection_id}.json
    └── Devices/{device_id}/
        ├── Camera/
        ├── Screenshots/
        ├── Pictures/
        ├── Movies/
        └── WeChat/
```

设备配置分文件，设备媒体写入仅允许当前账号下当前设备的子树。跨设备可以读取账号的已注册设备及其媒体。集合保存成员 UUID，引用同一批云端文件，例如 `family.json` 和 `work.json`。共享配置使用预期 ETag 处理并发，写入方式和 JSON 合约在对应阶段验证。云端文件以 `(driveId, driveItemId)` 定位，名称和父目录可变。

## 关键数据流

| 场景 | 数据流 |
| --- | --- |
| 启动与注册 | MSAL 恢复账号 → 解析 Drive → 加载安装的设备 UUID → 查找或创建目录 → 同步设备配置。 |
| 扫描与备份 | MediaStore 或已获授权的 SAF → Room 本地索引 → 应用备份规则 → 持久化任务 → Worker 传输 → 独立读取云端元数据验证 → 事务提交云端索引、关联与任务结果。 |
| 云端同步 | Graph 枚举注册与媒体 → 分页读取或 Delta → 按标识幂等写入 Room → 提交游标 → Flow 刷新时间线和来源筛选。游标作用域待验证。 |
| 图片与视频 | 先查独立离线原图存储和本地现有副本，再按场景加载云端缩略图或原文件；临时缓存可淘汰，主动离线下载由任务管理。 |
| 本地清理 | 从索引形成候选 → 用户确认 → 重新核验云端和本地版本 → 调用 Android 本地删除授权及执行 → 本地复查并更新事实。 |
