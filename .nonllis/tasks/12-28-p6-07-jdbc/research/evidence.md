# P6-07 调研

| 依据 | 取舍与验证 |
| --- | --- |
| `chain-mysql/src/main/java/com/non/chain/mysql/MysqlChatMemoryStore.java:41–108` 和 `chain-postgres/src/main/java/com/non/chain/postgres/PostgresChatMemoryStore.java:41–106` | 旧版按外部会话 ID 删后重写。改以四项身份为归属、按版本追加批次，检查单批完整性和并发冲突。 |
| `chain-mysql/src/main/java/com/non/chain/mysql/MysqlTraceStore.java:43–103` 和 `chain-postgres/src/main/java/com/non/chain/postgres/PostgresTraceStore.java:43–103` | 旧版逐跨度删除、插入和回放。1.0 持久化已完成的完整 Trace 并独立绑定归属。 |
| `nonchain-agent/src/main/java/io/github/nondirectional/nonchain/agent/SessionStore.java:8–22`、`InMemorySessionStore.java:18–55`、`Transcript.java:7–32` | 会话的非空批次和工具配对、清空后保留版本、系统角色排除均为既有约定。旧系统消息用例需改成拒绝写入且无版本变化。 |
| `nonchain-agent/src/main/java/io/github/nondirectional/nonchain/agent/TraceStore.java:6–16`、`TranscriptCodec.java:22–61` 与 `TraceCodec.java:18–67` | 复用版本化 JSON，不在 JDBC 复制模型、运行 ID 解析和录制逻辑。验证版本和 ID 不匹配时不交付。 |
| `docs/overview/module-boundaries-1.0.md:30,39,58,93` 与 `docs/overview/test-migration-1.0.csv:596–629` | JDBC 字节码只直接引用 agent 和 JDK。既有 34 行逐项对照同一套测试。真实 8.0 和 17 由独立容器运行，H2 仅用于日常回归。 |
| `chain-mysql/src/test/java/com/non/chain/mysql/MysqlChatMemoryStoreTest.java:112–123` 与同名 PostgreSQL 场景，`MysqlTraceStoreTest.java:104–142`、`PostgresTraceStoreTest.java:93–124` | 系统消息入库、错误跨度的原始异常正文、用 graph_run 与 agent_run 区分根类型均与新契约冲突。相应六项改为明确的拒绝、固定错误分类、不同运行 ID 的同会话隔离。保留其他可观察断言。 |
| 临时回环节点 JDBC 预验 | MySQL 8.0.46 与 Connector/J 9.2.0 默认可重复读，PostgreSQL 17.11 与 42.7.7 默认读已提交。均已实际执行查询，写入时统一使用读已提交与归属行锁。 |

## 逐项迁移

按 CSV 行号对照原方法。目标方法由本地和隔离的 JDK 21 报告共同核对。

| 行 | 目标测试 | 行为 |
| --- | --- | --- |
| 596 | `SessionStoreContractTest#testGetMessagesEmpty` | 保留行为。在对应数据库校验空记录、删除、身份隔离、角色和工具消息的有序往返 |
| 597 | `SessionStoreContractTest#testUpdateAndGetMessages` | 主动变更。用版本化批量追加替代整段覆盖，写入冲突不重复追加 |
| 598 | `SessionStoreContractTest#appendPreservesHistoryUntilExplicitClear` | 主动变更。用版本化批量追加替代整段覆盖，写入冲突不重复追加 |
| 599 | `SessionStoreContractTest#testDeleteMessages` | 保留行为。在对应数据库校验空记录、删除、身份隔离、角色和工具消息的有序往返 |
| 600 | `SessionStoreContractTest#testConversationIsolation` | 保留行为。在对应数据库校验空记录、删除、身份隔离、角色和工具消息的有序往返 |
| 601 | `SessionStoreContractTest#testToolCallsRoundTrip` | 保留行为。在对应数据库校验空记录、删除、身份隔离、角色和工具消息的有序往返 |
| 602 | `SessionStoreContractTest#systemMessagesStayOutOfHistory` | 主动变更。系统指令只允许独立编解码。批量追加拒绝系统角色且历史与版本保持不变 |
| 603 | `SessionStoreContractTest#testMessageOrderPreserved` | 保留行为。在对应数据库校验空记录、删除、身份隔离、角色和工具消息的有序往返 |
| 604 | `TraceStoreContractTest#recordAndGetTraceRoundTrip` | 主动变更。在对应数据库中验证运行层级和元数据回放，正文按录制策略存取 |
| 605 | `TraceStoreContractTest#attributesWithMessagesRoundTrip` | 主动变更。明确录制权限与会话归属，分别检查默认元数据和授权后的脱敏正文 |
| 606 | `TraceStoreContractTest#errorSpanRoundTrip` | 主动变更。原始异常文本改为终态与已批准的错误分类。校验错误跨度、运行状态和安全错误原因 |
| 607 | `TraceStoreContractTest#recordIsIdempotent` | 保留行为。在对应数据库校验读写往返、幂等、运行隔离、错误状态及序列化 |
| 608 | `TraceStoreContractTest#multipleRuntimeIdsIsolated` | 主动变更。不同运行 ID 仍分别归属同一会话。1.0 只保存 Agent 运行树，工作流节点关联由应用导出 |
| 609 | `TraceStoreContractTest#getTraceReturnsEmptyForUnknown` | 保留行为。在对应数据库校验读写往返、幂等、运行隔离、错误状态及序列化 |
| 610 | `TraceStoreContractTest#persistedTraceIsJsonSerializable` | 保留行为。在对应数据库校验读写往返、幂等、运行隔离、错误状态及序列化 |
| 611 | `TraceStoreContractTest#recordNullIsNoop` | 保留行为。在对应数据库校验读写往返、幂等、运行隔离、错误状态及序列化 |
| 612 | `TraceStoreContractTest#explicitOwnerSeparatesIdenticalRunIds` | 主动变更。明确录制权限与会话归属，分别检查默认元数据和授权后的脱敏正文 |
| 613 | `SessionStoreContractTest#testGetMessagesEmpty` | 保留行为。在对应数据库校验空记录、删除、身份隔离、角色和工具消息的有序往返 |
| 614 | `SessionStoreContractTest#testUpdateAndGetMessages` | 主动变更。用版本化批量追加替代整段覆盖，写入冲突不重复追加 |
| 615 | `SessionStoreContractTest#appendPreservesHistoryUntilExplicitClear` | 主动变更。用版本化批量追加替代整段覆盖，写入冲突不重复追加 |
| 616 | `SessionStoreContractTest#testDeleteMessages` | 保留行为。在对应数据库校验空记录、删除、身份隔离、角色和工具消息的有序往返 |
| 617 | `SessionStoreContractTest#testConversationIsolation` | 保留行为。在对应数据库校验空记录、删除、身份隔离、角色和工具消息的有序往返 |
| 618 | `SessionStoreContractTest#testToolCallsRoundTrip` | 保留行为。在对应数据库校验空记录、删除、身份隔离、角色和工具消息的有序往返 |
| 619 | `SessionStoreContractTest#systemMessagesStayOutOfHistory` | 主动变更。系统指令只允许独立编解码。批量追加拒绝系统角色且历史与版本保持不变 |
| 620 | `SessionStoreContractTest#testMessageOrderPreserved` | 保留行为。在对应数据库校验空记录、删除、身份隔离、角色和工具消息的有序往返 |
| 621 | `TraceStoreContractTest#recordAndGetTraceRoundTrip` | 主动变更。在对应数据库中验证运行层级和元数据回放，正文按录制策略存取 |
| 622 | `TraceStoreContractTest#attributesWithMessagesRoundTrip` | 主动变更。明确录制权限与会话归属，分别检查默认元数据和授权后的脱敏正文 |
| 623 | `TraceStoreContractTest#errorSpanRoundTrip` | 主动变更。原始异常文本改为终态与已批准的错误分类。校验错误跨度、运行状态和安全错误原因 |
| 624 | `TraceStoreContractTest#recordIsIdempotent` | 保留行为。在对应数据库校验读写往返、幂等、运行隔离、错误状态及序列化 |
| 625 | `TraceStoreContractTest#multipleRuntimeIdsIsolated` | 主动变更。不同运行 ID 仍分别归属同一会话。1.0 只保存 Agent 运行树，工作流节点关联由应用导出 |
| 626 | `TraceStoreContractTest#getTraceReturnsEmptyForUnknown` | 保留行为。在对应数据库校验读写往返、幂等、运行隔离、错误状态及序列化 |
| 627 | `TraceStoreContractTest#persistedTraceIsJsonSerializable` | 保留行为。在对应数据库校验读写往返、幂等、运行隔离、错误状态及序列化 |
| 628 | `TraceStoreContractTest#recordNullIsNoop` | 保留行为。在对应数据库校验读写往返、幂等、运行隔离、错误状态及序列化 |
| 629 | `TraceStoreContractTest#explicitOwnerSeparatesIdenticalRunIds` | 主动变更。明确录制权限与会话归属，分别检查默认元数据和授权后的脱敏正文 |

## 实施与验收证据

- Agent 适配层先以缺失入口复现，补齐后 20 项通过。第 2、3 片会话和 Trace 分别 9 项，在 H2、MySQL 8.0.46 和 PostgreSQL 17.11 上通过。新建适配器后能读到前次数据，实测同名会话与相同运行 ID 的九种归属隔离。真实 Agent 运行使用离线模型，录制策略拒绝、授权脱敏和私密优先分别验证。
- 第 4 片首次故障注入有两项失败。提交失败或版本冲突已回滚，归还连接时却保留非自动提交状态。成功回滚后恢复连接原值，回滚本身失败则禁止切换自动提交。复验 11 项通过，另测手动事务连接被拒绝，宿主事务没有被提交或回滚。提交后丢回执只发起一次提交，成功写入的完整批次可回查。
- `mvn -o -B -ntp -f nonchain-parent/pom.xml -pl :nonchain-jdbc -am clean verify` 通过 555 项，含 JDBC 30 项。对本机独立临时节点分别复验 30 项全部通过。`bash integrations/nonchain-jdbc/test-jdbc.sh -o` 在另一组全新数据库执行初版各 29 项并回收，完整复验包括新增手动事务用例。
- `javac --release 21 -Xlint:all -Werror` 和 `jdeps` 验证 JDBC 生产代码仅直接使用 Agent、`java.base` 和 `java.sql`。离线重复适配和并发测试 250 轮通过。将上表 34 项核对为 18 项保留、16 项主动变更，原始键及目标路径均保留。

## 首轮独立评审后的复验

- 驱动抛出带标记的非致命错误时，旧版本的外层捕获漏掉了 `Error`。用独立数据源复现原始 `AssertionError` 透出，并让 `JdbcFailureTest` 在借用连接时抛出的 `IOError` 上先失败。修复后在资源关闭后统一净化，验证借用、提交、回滚、关闭四条路径，`StackOverflowError` 仍向外传播。
- 仅检查端口映射无法判断 Docker 守护进程是否在本机。用本地命令替身模拟远程上下文和 `DOCKER_HOST`，修复前两次均尝试执行 `run`，未连接远端。现在固定本机 Unix 套接字，两种配置均在创建前停止，`run` 合计零次。
- 复验并发及故障 13 项、JDBC 及依赖 `clean verify` 556 项、MySQL 与 PostgreSQL 各 31 项、严格编译、字节码依赖和 250 轮重复均通过。仓库外 BOM 应用使用本地模型和数据库驱动，持久化两条消息，重建适配器后回放仅含元数据的 Trace。

## 第二轮独立评审后的复验

- 主异常为 SQL 错误或版本冲突，且资源关闭同时抛出致命错误时，自动资源管理把后者记作附加异常。独立探针和新增回归在旧实现上分别得到普通存储错误和版本冲突。分类前沿附加异常检查致命错误，按引用去重，避免循环。复验两条路径均传播原始致命错误。并发与故障 14 项、JDBC 及依赖 `clean verify` 557 项通过，含 JDBC 32 项。
- 接入文档补充停机顺序。先拒绝新请求，等待已获准的同步与异步调用结束后才释放连接池，避免中断提交和 Trace 保存。
- 修复后在真实 MySQL 8.0.46 和 PostgreSQL 17.11 分别复验 32 项，另复验 250 轮离线适配与并发测试、严格编译和依赖检查，全部通过。

## 第三轮独立评审后的复验

- 继续检查发现，驱动可能关闭附加异常记录，或在操作与资源关闭时抛出同一个错误实例。前一版依赖事后遍历，在两种独立探针上都把原始致命错误误报为普通存储失败。新增回归先失败，再改为在资源关闭时直接确定错误优先级。连接、语句与结果集共用 `JdbcWork.use`，每个资源只关闭一次。普通错误与版本冲突不会附带私有诊断，操作或关闭触发致命错误时直接传播。
- 原有两种双故障、新的禁用附加记录和复用同一错误对象均以独立探针核对原对象。语句和结果集也分别注入双重故障。并发与故障 15 项、JDBC 及依赖 `clean verify` 558 项、MySQL 8.0.46 和 PostgreSQL 17.11 各 33 项、严格编译、字节码依赖和 250 轮离线复验均通过。
