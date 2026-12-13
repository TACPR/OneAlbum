# Microsoft Graph API 规范

## 登录与传输边界

使用 MSAL Android 公共客户端和 delegated `Files.ReadWrite`，Entra 注册须支持个人 Microsoft 账号，Android 重定向 URI 与包名和签名匹配。交互登录只在前台启动。按当前账号静默获取令牌，MSAL 要求交互时暂停后台任务并通知页面。账号、Drive 和设备所有权在执行任务前复查。仅当实际调用需要时评估 `User.Read`。`/me/drive` 已公布个人账号的文件权限，Sprint 1 实测授权和登录。

Graph 请求使用 `https://graph.microsoft.com/v1.0` 和 Bearer Token。预授权的上传、下载和缩略图地址按独立请求处理，禁止附带 Graph Bearer Token。服务器分页和 Delta 链接按原值使用，且验证可信 Graph 主机；不要根据页大小判断终止。

## 请求清单

| 用途 | HTTP 请求 | 处理要求 |
| --- | --- | --- |
| 获取 Drive 和根目录 | `GET /me/drive`、`GET /me/drive/root` | 保存 Drive ID 和根目录 item ID 并检查账号绑定。 |
| 枚举目录 | `GET /me/drive/items/{id}/children` | 跟随 `@odata.nextLink`；用 `folder`、`file` 等 facet 区分类型。 |
| 创建目录 | `POST /me/drive/items/{parent-id}/children` | JSON 包含 `name`、`folder: {}`、`@microsoft.graph.conflictBehavior: "fail"`。发生冲突时重查同名子项、父目录和类型，复用匹配目录。用逐段编码处理路径。 |
| 查询元数据 | `GET /me/drive/items/{id}` | 读取和验证 `id`、`parentReference`、`size`、`eTag`、`cTag`、`file.hashes`、`photo`、`video` 和时间字段。返回字段可能因格式和账号而异。 |
| 上传小文件 | `PUT /me/drive/items/{parent-id}:/{filename}:/content` | 请求体为文件内容。文档上限 250 MB。Demo 使用独立唯一文件名。正式备份的同名防覆盖策略待验证。 |
| 创建上传会话 | `POST /me/drive/items/{parent-id}:/{filename}:/createUploadSession` | 新文件使用父目录加文件名的形式；已有目标可用 `/me/drive/items/{id}/createUploadSession`。显式设置冲突行为，记录受保护的 `uploadUrl` 与到期时间。 |
| 会话上传和查询 | `PUT {uploadUrl}`、`GET {uploadUrl}` | PUT 带 `Content-Length` 与 `Content-Range: bytes start-end/total`，按顺序上传，单片小于 60 MiB，非末片为 320 KiB 的整数倍。202 是未完成，以 `nextExpectedRanges` 恢复；200/201 返回 DriveItem 后独立验证。 |
| 获取缩略图 | `GET /me/drive/items/{id}/thumbnails` | 缩略图返回候选尺寸及 URL。按 DriveItem 版本和尺寸缓存实际图像；缩略图可能暂不可用，给出占位和重试方式。 |
| 下载原文件 | `GET /me/drive/items/{id}/content` | 处理 302 到预授权 URL，不转发授权头。需要续传时将 Range 发送给下载 URL；验证 206 的 `Content-Range`，收到 200 时从头保存。URL 过期后重新获取并复查版本。 |
| 增量同步 | `GET /me/drive/root/delta` | v1.0 公开文档列出根目录接口。交接中的 `GET /me/drive/items/{id}/delta` 和每设备游标为待验证方案。先验证个人账号，再决定最终作用域。 |
| 云端 JSON 配置 | 读取 DriveItem 和内容；写入方式待验证 | 设备配置按 UUID 写入。集合读取时保留基线 ETag；验证所选写入端点的条件更新语义后才启用多人同账号并发编辑。 |

## 验证、分页与重试

- 上传确认独立读取 DriveItem，核对 Drive、目标父目录、item ID、大小和可得版本或内容证据。ETag 是版本条件，不能充当内容 SHA-256。清理所需的更强证据见安全文档。
- Delta 按 `@odata.nextLink` 处理完所有页，最终提交 `@odata.deltaLink`；处理重复项、删除标记和移动。410 或无效游标按服务端重同步提示作全量对账，全量完成前保留旧索引。
- 401 先静默刷新一次，再按 MSAL 要求提示登录；403 显示实际授权或策略问题。404 依操作区分对象缺失、会话失效或链接过期。
- 409/412 读取当前对象和版本再协调，禁止盲目重发覆盖。上传片段 416 时先查询会话进度。配额不足进入等待用户处理，空间恢复后再排队。
- 429 和带 `Retry-After` 的暂时性错误优先遵循服务器等待时间。网络超时与可重试 5xx 使用有上限的指数退避与抖动。写操作结果不明确时先查询现状，确认可安全重试后再执行。
- 只记录 HTTP 状态、Graph 错误码、请求 ID、耗时及脱敏的任务标识。禁止记录授权头、会话 URL、下载 URL、缩略图 URL 和响应正文中的敏感信息。

## 官方参考

- [Drive 获取](https://learn.microsoft.com/en-us/graph/api/drive-get?view=graph-rest-1.0)
- [目录创建](https://learn.microsoft.com/en-us/graph/api/driveitem-post-children?view=graph-rest-1.0)
- [小文件上传](https://learn.microsoft.com/en-us/graph/api/driveitem-put-content?view=graph-rest-1.0)
- [Upload Session](https://learn.microsoft.com/en-us/graph/api/driveitem-createuploadsession?view=graph-rest-1.0)
- [下载与 Range](https://learn.microsoft.com/en-us/graph/api/driveitem-get-content?view=graph-rest-1.0)
- [缩略图](https://learn.microsoft.com/en-us/graph/api/driveitem-list-thumbnails?view=graph-rest-1.0)
- [Delta](https://learn.microsoft.com/en-us/graph/api/driveitem-delta?view=graph-rest-1.0)
- [限流](https://learn.microsoft.com/en-us/graph/throttling)
