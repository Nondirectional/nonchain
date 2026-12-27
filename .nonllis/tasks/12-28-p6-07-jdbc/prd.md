# P6-07 共享 JDBC 会话和 Trace 存储

Tier: large

## Goal

使用一套 Java 21 JDBC 逻辑在 MySQL 与 PostgreSQL 上持久化会话和运行 Trace，能按完整归属加载、原子追加和清空，验证并发冲突、回执不确定、重复保存和跨范围隔离。

## Requirements

- 依据 `docs/overview/refactor-1.0.md:64,90,126,223–227`、`docs/overview/module-boundaries-1.0.md:30,58,93`、`docs/overview/test-migration-1.0.md:66`、CSV 第 596–629 行。替换 `chain-mysql` 和 `chain-postgres` 的重复写入逻辑，不删除旧版模块或操作用户旧表。
- 在 `integrations/nonchain-jdbc` 提供显式建表、带版本的会话加载和原子批量追加、按键清空、完整运行 Trace 保存与回放。仅依赖 Agent 存储契约与 JDK，应用提供数据源、对应方言和驱动。需要把 `Message`、`RunId` 转成持久化输入的部分留在 `nonchain-agent`，复用既有版本化编码与校验。没有新增运行期 SDK 或驱动依赖。
- 绑定 `SessionKey` 的租户、用户、Agent 与会话四个字段，精确区分大小写、空白、补充字符与分隔符。只将已完成的交互组写入会话。历史按版本追加，不重写旧批次。清空也推进版本。只在确认冲突时抛 `SessionConflictException`。写入后丢失回执不得自动重放。数据库故障不向公开诊断复制 SQL、标识、正文或驱动异常。
- `TraceStore` 只接收已经按录制权限处理的 `RunTrace`。同一归属和运行 ID 对应一份完整结果。允许同名会话和相同运行 ID 在其他范围独立存在。提供 H2 离线回归与 MySQL 8.0、PostgreSQL 17 两种真实数据库的相同契约测试。集成脚本只使用本机随机回环端口的临时容器，退出后回收。
- 更新模块使用说明、迁移清单、路线图与规范。旧表转换、真实线上迁移、分布式锁、长期记忆后端、发布和多用户综合场景不在本项。

## Acceptance Criteria

- [x] 加载空会话、同一数据源重建适配器、消息和工具组顺序、追加版本和清空后的旧版本冲突符合内存契约。系统消息不能混入历史。
- [x] 相同版本竞争只提交一个完整批次，旧快照不可写。冲突、回滚与提交回执丢失可区分，空记录不掩盖损坏的数据。完整归属检查覆盖租户、用户、Agent 与会话。
- [x] 运行状态、用量、跨度、错误和授权后的属性可回放。保存幂等、按范围查询、未知和空标识、空 Trace 与篡改内容有回归。
- [x] 独立临时节点上 MySQL、PostgreSQL 分别验证建表、会话、Trace 和并发故障。34 项迁移完成对应判断。驱动只供测试，应用侧独立消费 BOM，字节码无下层模块直连。
- [x] 模块、完整工程、三套 JDK 的既有回归、文档和独立评审均通过。

## Plan

根目录执行。`agent` 表示 `mvn -o -B -ntp -f nonchain-parent/pom.xml -pl :nonchain-agent -am -Dsurefire.failIfNoSpecifiedTests=false`，`jdbc` 改用 `-pl :nonchain-jdbc`。各片先验证边界，再实施并复验。

1. 30 分钟。核对 Agent 的批次和 Trace 持久化入口、编码校验。`agent -Dtest=StorageAdapterTest,InMemorySessionStoreTest,TranscriptCodecTest,TraceCodecTest test`。
2. 40 分钟。建表、归属编码、连接管理与版本化会话追加和清空。`jdbc -Dtest=SessionStoreContractTest test`。
3. 35 分钟。运行记录、幂等回读及范围隔离。`jdbc -Dtest=TraceStoreContractTest test`。
4. 45 分钟。会话竞争、提交不确定、损坏和回滚。`jdbc -Dtest=JdbcConcurrencyTest,JdbcFailureTest test`、`jdbc clean verify`。
5. 45 分钟。`bash integrations/nonchain-jdbc/test-jdbc.sh -o` 在真实 MySQL 和 PostgreSQL 复验完整契约。核对旧测试 34 行及说明、`jdeps` 和独立 BOM 消费。
6. 40 分钟。父工程和 JDK 11、17、21 根 `mvn -o clean verify`、真实服务复测、专项重复、严格编译、迁移表和 `git diff --check`。必需独立评审后判断规范，复查与独立复审后提交归档。
