# P7-02 调研

| 依据 | 结论 |
| --- | --- |
| `docs/overview/refactor-1.0.md:245–256`、`docs/overview/test-migration-1.0.csv:23,45–46` | 以五项场景和三个原方法为验收清单。需真实存储与同步、流式和 Trace 开关的交叉验证。 |
| `chain/src/test/java/com/non/chain/agent/AgentContextConcurrencyTest.java:30–172` | 旧实现包含第三个匿名调用、两种排队顺序、两次父工具和两次子工具、三轮父模型、资料是否继承及历史隔离。1.0 使用第三个已认证身份，正文仅交给授权通道。 |
| `chain/src/test/java/com/non/chain/agent/AgentDelegationAuthorizationTest.java:270–382` | 原用例分别核对同名会话、子工具资源和 Trace 上下文、屏障期间资源句柄不变。保留原方法名并在同一 Agent 和运行时下扩大并发覆盖。 |
| `nonchain-agent/src/main/java/io/github/nondirectional/nonchain/agent/ChildInput.java:17–44`、`ToolContext.java:38–44`、`RunContext.java:48–101` | 资料快照和交互历史分别显式继承。宿主偏好必须校验实际作用域、私密状态、可写动作与独立授权。 |
| `nonchain-agent/src/main/java/io/github/nondirectional/nonchain/agent/RunEngine.java:203–224`、`RunResult.java:69–84` | 成功依赖必要的会话回执。子运行只累加实际模型调用，缺失任一真实报告时总用量未知。 |
| `integrations/nonchain-jdbc/src/test/java/io/github/nondirectional/nonchain/jdbc/JdbcFixture.java:14–75`、`integrations/nonchain-jdbc/test-jdbc.sh:5–69` | 应用可重用测试选择约定。驱动声明保持在测试依赖。外部数据库测试由本机临时容器承载，端口、连接与生命周期由脚本控制。 |
| `examples/quickstarts/agent` | 上一阶段已经逐项演示工具、偏好、两次压缩和审批。本阶段补充真实存储、贯穿父子操作的身份校验、完整组合及累计用量，不把示例入口增加为运行时依赖。 |

## 逐项迁移

按 CSV 行号对照原方法。目标方法由本地和隔离的 JDK 21 报告共同核对。

| 行 | 目标测试 | 行为 |
| --- | --- | --- |
| 23 | `PersonalAgentIsolationTest#sharesAnAgentAcrossPrivateUsersAndLegacyWithParallelToolsAndQueuedDelegation` | 主动变更。保留多用户并发、排队委派、工具与 Trace 隔离，旧匿名分支改为第三个已认证身份，默认不录制正文 |
| 45 | `PersonalAgentIsolationTest#abSameSessionNameConcurrentIsolationAndTracePropagation` | 保留行为。屏障制造并发，共享外部会话名时句柄、历史和 Trace 均隔离 |
| 46 | `PersonalAgentIsolationTest#abTrulyConcurrentRunsWithBarrierDoNotCrossHandles` | 保留行为。屏障制造并发，共享外部会话名时句柄、历史和 Trace 均隔离 |

## 实施与验收证据

- 先运行缺少宿主、委派、偏好和控制夹具的测试，再分片通过。`PersonalAgentIsolationTest` 三项覆盖同步与流式、Trace 开关、两种排队顺序和可选的第三位用户。`PersonalAgentStorageTest` 三项验证重开、错误绑定、版本冲突和竞争写入。`PersonalAgentControlsTest` 四项验证连续摘要、排队及交付撤权与审批重放。`mvn -o -B -ntp -f nonchain-parent/pom.xml -pl :integration-tests -am '-Dtest=PersonalAgent*Test' -Dsurefire.failIfNoSpecifiedTests=false clean test` 共 10 项，零失败、错误或跳过。
- H2 完整组在虚拟线程调度并行度 1、2、8 下各自复跑 15 轮。最初对整个目标撤权会隐藏候选并返回 `TOOL_NOT_AVAILABLE`。改为撤销具体已登记子任务，核对 `TOOL_DENIED` 和零模型调用。交付撤权在父运行已等待结果、子运行发布终态时发生，父输入、输出和会话均无草稿。
- 在仓库外分别模拟所有子代理都继承资料、存储忽略归属、会话冲突误报成功、跳过摘要输入上限和接受前一步审批。五项变更各自被对应断言捕获。重复批准反例在第二步产生了两条操作记录，正确实现只有一条。
- `bash integrations/nonchain-jdbc/test-jdbc.sh -o` 在独立副本分别通过 MySQL 8.0、PostgreSQL 17 的 33 项 JDBC 契约与 10 项综合验收。核对每项 XML 的实际引擎、端口和执行结果。额外复跑使用测试类路径，排除 Maven 报告中纯测试模块没有生成的主类目录，其余路径必须存在。两个数据库各自再运行 4 轮综合验收，结束后核对所有测试容器已移除。使用本机替身确认远程 Docker 上下文和 TCP 均在创建容器之前被拒绝。
