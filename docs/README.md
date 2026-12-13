# OneDrive Photo Library

项目名称暂定。面向使用同一个个人 Microsoft 账号的多台 Android 设备，以 OneDrive 保存照片和视频，实现独立备份、统一浏览、离线访问和安全清理本地空间。

当前已恢复 OneAlbum 0.4.2 源码并在仓库根目录的 `app/` 继续开发。独立 Graph Demo 已构建并打开真实登录入口。Entra 与双机验证进度见 [Sprint 1 验收记录](SPRINT_1.md)。

首个签名候选的构建、设备验证及正式发布待办见 [候选版验收记录](RELEASE_VALIDATION.md)。

## 构建和运行

正式工程从仓库根目录构建，MSAL 回调和安装要求见 [OneAlbum README](../README.md)。Sprint 1 的独立 `graph-demo/` 工程通过自己的 Gradle Wrapper 构建，账号和双机验证步骤见 [验收记录](SPRINT_1.md)。

## 规格入口

- [交接原文](../HANDOVER.md)
- [PRD](PRD.md) 定义产品范围、页面、优先级和验收条件。
- [架构](ARCHITECTURE.md) 定义技术栈、目录、依赖和数据流。
- [数据库](DATABASE.md) 定义拟议的 Room 表、约束、DAO 和迁移。
- [API 规范](API_SPEC.md) 定义 Graph 请求、响应和错误处理。
- [状态机](STATE_MACHINE.md) 定义事实来源、状态派生和任务恢复。
- [安全](SECURITY.md) 定义凭据、写入范围和清理边界。
- [实施方案](DEVELOPMENT_PLAN.md) 定义 Graph Demo、各开发阶段、正式发布及上线后维护的检查点。
- [测试计划](TEST_PLAN.md) 定义环境、测试用例和阶段验收。
- [待验证事项](OPEN_ISSUES.md) 记录问题、原因、建议和决定时点。
- [AI 开发规则](AI_DEVELOPMENT_RULES.md) 定义开发前后应遵循的约束。
