# Room 数据库设计

以下为实施草案，尚未锁定为可发布 schema。每个账号与 Drive 使用独立索引命名空间，切换后暂停旧账号任务并隔离文件。以下字段和外键均以单个命名空间为前提。Kotlin String 对应 TEXT，Long 对应 INTEGER，布尔以 INTEGER 0/1 存储，枚举存稳定字符串。时间统一存 UTC epoch 毫秒，大小和偏移为字节。字段后缀 `?` 表示允许为空。建议标识主键使用稳定的应用 ID 或服务端 ID，关联所需的历史记录保留直到同步及任务恢复完成。

## 实体和约束

| 表 / Room Entity | 字段 | 约束与查询索引 |
| --- | --- | --- |
| `devices` / `DeviceEntity` | `deviceId TEXT, displayName TEXT, folderItemId TEXT?, registrationItemId TEXT?, registrationETag TEXT?, registrationState TEXT, lastSeenAt INTEGER?, backupState TEXT?, updatedAt INTEGER` | PK deviceId。UNIQUE folderItemId。按 lastSeenAt 查设备列表。 |
| `local_media` / `LocalMediaEntity` | `localId TEXT, deviceId TEXT, sourceType TEXT, sourceKey TEXT, uri TEXT, albumKey TEXT?, name TEXT, mimeType TEXT?, sizeBytes INTEGER?, width INTEGER?, height INTEGER?, durationMs INTEGER?, exifTakenAt INTEGER?, mediaStoreTakenAt INTEGER?, createdAt INTEGER?, modifiedAt INTEGER?, versionKey TEXT?, sha256 TEXT?, availability TEXT, lastSeenAt INTEGER` | PK localId。FK deviceId → devices。UNIQUE (deviceId, sourceType, sourceKey)。索引 (deviceId, albumKey)、(deviceId, availability)。sourceKey 由媒体卷与提供者标识构成或使用已授权的 SAF 文档身份。 |
| `cloud_media` / `CloudMediaEntity` | `itemId TEXT, deviceId TEXT, parentItemId TEXT?, name TEXT, mimeType TEXT?, sizeBytes INTEGER?, width INTEGER?, height INTEGER?, durationMs INTEGER?, graphTakenAt INTEGER?, createdAt INTEGER?, modifiedAt INTEGER?, eTag TEXT?, cTag TEXT?, hashAlgorithm TEXT?, contentHash TEXT?, availability TEXT, lastSeenAt INTEGER` | PK itemId，在当前 Drive 内使用。FK deviceId → devices。索引 (deviceId, parentItemId)、(deviceId, availability)。 |
| `media_assets` / `MediaAssetEntity` | `assetId TEXT, localId TEXT?, cloudItemId TEXT?, originDeviceId TEXT, effectiveTakenAt INTEGER?, takenAtSource TEXT?, verifiedAt INTEGER?, verifiedLocalVersion TEXT?, verifiedCloudVersion TEXT?, verifiedSizeBytes INTEGER?, verificationMethod TEXT?, verifiedDigest TEXT?, offlinePath TEXT?, offlineCloudVersion TEXT?, offlineSizeBytes INTEGER?` | PK assetId。FK localId → local_media，cloudItemId → cloud_media，originDeviceId → devices。UNIQUE localId 和 cloudItemId。按 (effectiveTakenAt, assetId) 及 (originDeviceId, effectiveTakenAt, assetId) 查时间线。 |
| `backup_rules` / `BackupRuleEntity` | `ruleId TEXT, deviceId TEXT, enabled INTEGER, mediaType TEXT, sourceType TEXT, sourceSelector TEXT, targetCategory TEXT, networkPolicy TEXT, updatedAt INTEGER` | PK ruleId。FK deviceId → devices。UNIQUE (deviceId, mediaType, sourceType, sourceSelector)。索引 (deviceId, enabled)。 |
| `upload_tasks` / `UploadTaskEntity` | `taskId TEXT, localId TEXT, sourceVersion TEXT, targetParentItemId TEXT, targetName TEXT, state TEXT, expectedSizeBytes INTEGER, uploadedBytes INTEGER, sessionSecretRef TEXT?, sessionExpiresAt INTEGER?, resultItemId TEXT?, attemptCount INTEGER, nextAttemptAt INTEGER?, updatedAt INTEGER, errorCode TEXT?` | PK taskId。FK localId → local_media。UNIQUE (localId, sourceVersion, targetParentItemId, targetName)。索引 (state, nextAttemptAt)。 |
| `download_tasks` / `DownloadTaskEntity` | `taskId TEXT, cloudItemId TEXT, cloudVersion TEXT, purpose TEXT, state TEXT, temporaryPath TEXT?, expectedSizeBytes INTEGER?, receivedBytes INTEGER, attemptCount INTEGER, nextAttemptAt INTEGER?, updatedAt INTEGER, errorCode TEXT?` | PK taskId。FK cloudItemId → cloud_media。UNIQUE (cloudItemId, cloudVersion, purpose)。索引 (state, nextAttemptAt)。整本相册生成逐文件任务。 |
| `cleanup_tasks` / `CleanupTaskEntity` | `taskId TEXT, batchId TEXT, localId TEXT, cloudItemId TEXT, sourceVersion TEXT, state TEXT, confirmedAt INTEGER?, checkedAt INTEGER?, updatedAt INTEGER, errorCode TEXT?` | PK taskId。FK localId → local_media，cloudItemId → cloud_media。UNIQUE (batchId, localId)。索引 (localId, state)、(batchId, state)。事务检查同一文件只有一个活动清理任务。 |
| `collections` / `CollectionEntity` | `collectionId TEXT, name TEXT, cloudItemId TEXT?, baseETag TEXT?, baseJson TEXT?, pendingJson TEXT?, syncState TEXT, updatedAt INTEGER` | PK collectionId。UNIQUE cloudItemId。索引 syncState。baseJson 用于保留集合编辑的共同基线。 |
| `collection_members` / `CollectionMemberEntity` | `collectionId TEXT, deviceId TEXT` | 复合 PK (collectionId, deviceId)。FK collectionId → collections，deviceId → devices。索引 deviceId。 |
| `sync_cursors` / `SyncCursorEntity` | `scopeKey TEXT, deltaLink TEXT?, nextLink TEXT?, scanGeneration TEXT?, syncedAt INTEGER?` | PK scopeKey。记录作用域和分页恢复；作用域见待验证事项。链接视为不透明数据。 |
| `thumbnail_cache` / `ThumbnailCacheEntity` | `itemId TEXT, variant TEXT, cloudVersion TEXT, cachePath TEXT, bytes INTEGER, lastAccessAt INTEGER` | 复合 PK (itemId, variant, cloudVersion)。FK itemId → cloud_media。索引 lastAccessAt。 |
| `app_settings` / `AppSettingEntity` | `key TEXT, valueJson TEXT, updatedAt INTEGER` | PK key。只保存非敏感的账号内设置。 |

资产可从单端记录创建，获得同一版本的可信关联后再合并。关联为空以支持单端资产和同步过渡。上传来源版本必须按授权可读的稳定信息复查。用户主动离线文件单独保存到资源记录并计算实际可用性。可清理性用 `local_media` 对应的原始本地副本和验证证据计算。媒体权限变化记为未知或不可访问，明确复查后才标为缺失。

## DAO 与事务

- DeviceDao 与 CollectionDao 管理注册、配置和成员，成员或配置冲突用事务提交。设备缺失先标记，保留历史归属。
- LocalMediaDao 管理按授权范围的扫描代次、文件变更与可访问性。CloudMediaDao 幂等 upsert 并记录明确的删除事件。
- MediaAssetDao 提供可分页的时间线 Flow、设备/相册筛选、详情和清理候选。清理资格的实时复核在业务用例中完成。
- TaskDao 按任务类型提供入队去重、事务认领、进度更新、可恢复任务查询。Worker 重启可按持久化事实重新核对认领。上传验证通过时一起提交 CloudMedia、MediaAsset 与任务结果。
- SyncCursorDao 将分页进度与该页数据一并提交；最终页事务提交 deltaLink。全量重建仅在整个作用域扫描成功后处理未出现项。CacheDao 按最近访问时间选取普通淘汰项，SettingsDao 观察设置变化。
- 为外键查询补齐必要索引，完成关联清理和缓存引用回收后再删除记录；对任务历史及验证所依赖的实体优先保留或软删除。

## 迁移

启用 Room schema 导出并提交版本。已发布版本升级提供显式 Migration 或经验证的 AutoMigration，让迁移保留离线索引、验证证据与未完成任务。用 MigrationTestHelper 覆盖支持的升级路径、外键、唯一约束及旧数据回读。涉及文件路径时验证数据库和实际文件可恢复，并在同一版本处理协调；正式应用禁用破坏性迁移兜底。
