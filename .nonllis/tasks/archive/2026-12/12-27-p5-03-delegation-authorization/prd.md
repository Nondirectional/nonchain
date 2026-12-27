# P5-03 子任务启动、控制与交付时的动态授权复核

Tier: large

## Goal

让父运行在子任务排队、启动、控制和交付期间及时执行撤权决定，阻止未授权的操作和正文传递，同时保留其他获准任务的结果。

## Requirements

- 对应 `docs/overview/refactor-1.0.md:53,181–185,202–206,227,252` 和 `docs/examples/target-api-1.0.md:189`。只改 1.0 Agent、相关测试、说明、迁移记录和规范。保留 P5-01、P5-02 的单层委派、运行隔离、队列、预算和取消语义。保留 0.x，不接入外部服务，不做 P5-04 人工审批。
- 按 `ToolDiscovery.java:61–76`、`ToolExecutor.java:89–152,261–280` 和 `DelegationCatalog.java:12–38` 检查工具名、目标、本轮发现快照、当前权限与本次父运行的后台记录。原始参数、实际绑定值、调用 ID 和宿主分配的子运行 ID 分开核对。普通工具入口不可直接执行委派。
- 在 `ChildRuns.java:26–50`、`ChildTask.java:75–167`、`RequestPlanner.java:92–145` 覆盖提交前、通知返回、排队后及模型和工具实际分发前的授权。拒绝登记时不创建可见记录，已登记但未启动的任务保留提交事实、唯一零步终态和启用的 Trace。
- 在 `ChildTask.java:198–256`、`ChildRuns.java:69–100`、`RunEngine.java:178–210` 核对转向、显式获取、隐式收集、后置处理和历史使用。等待期间撤销原委派权限时不得通过其他路径交付正文。仅拒绝一次控制请求时，不得借该请求转向或提前消费。隐式拒绝以原步骤和位置报告安全码，避免重复处理。
- 逐项对照 `docs/overview/test-migration-1.0.csv` 第 16–19、21–22、30、41–43、47–50、141、447–452 行。以 `DelegationAuthorizationTest.java` 为主要验收文件，保留来源键，按实际断言更新分类、计数、README 和路线图。

## Acceptance Criteria

- [x] 只有获准工具及目标可见和可执行。覆盖仅授权指定目标的成功路径、未发现的操作、未知或受限目标、伪造 ID、前台记录、同会话名的跨用户和跨父运行访问。拒绝时无未授权动作。
- [x] 排队期间撤权后，子模型和子工具调用数均为零，未报告启动或成功。分别验证登记前后、前置拦截器及开始事件返回后的撤权，核对进度、终态和 Trace。
- [x] 对查询和转向分别撤权。拒绝转向时下一轮没有新增消息，拒绝获取时无正文。正常、收尾轮次及并发场景中，按原始参数和原调用复核，只交付一次，其他获准记录不丢失。
- [x] 策略异常、后置处理期间撤权、已交付内容被再次选入历史等情形均安全停止或回填固定拒绝码。核对同步与流式的实际发送、会话写入、事件、Trace 和诊断，排除未获准的正文与策略私密信息。
- [x] 21 项迁移有逐条证据。P5-01、P5-02、跨模块、并发压力、三套 JDK、严格编译、独立消费、文档校验和独立只读评审通过。

## Plan

以下在仓库根执行。`agent` 代表 `mvn -o -f nonchain-parent/pom.xml -pl :nonchain-agent -am -Dsurefire.failIfNoSpecifiedTests=false`。

1. 30 分钟，验证目标发现、普通工具边界和记录归属。运行 `agent -Dtest=DelegationAuthorizationTest,DelegationDefinitionTest,ToolAuthorizationTest test`。
2. 40 分钟，用屏障覆盖登记前、进度回调、排队补位与执行前撤权，按失败用例补复核。运行 `agent -Dtest=DelegationAuthorizationTest,ChildInterceptorsTest,ChildProgressTest,BackgroundQueueTest test`。
3. 45 分钟，验证控制授权、原始参数、显式等待与隐式交付竞争，补齐拒绝通知。运行 `agent -Dtest=DelegationAuthorizationTest,BackgroundDeliveryTest,ChildCancellationTest test`。
4. 40 分钟，覆盖历史、摘要、估算、会话提交及诊断净化，复查同步与流式边界。运行 `agent -Dtest=DelegationAuthorizationTest,ChildRunContextTest,ChildRunBudgetTest,ChildRunPrivacyTest test` 和 `mvn -o -f nonchain-parent/pom.xml -pl :integration-tests -am clean test`。
5. 40 分钟，核对 21 项迁移、规范与文档。运行 `mvn -o -f nonchain-parent/pom.xml clean verify`、JDK 11/17/21 的 `mvn -o clean verify`、旧 Agent/Graph/State 专项、不同调度并行度的重复测试、`javac --release 21 -Xlint:all -Werror`、`jdeps`、独立 BOM 消费、示例和 `git diff --check`。独立评审通过后完成规范判断，变更后按原门槛复验与复审，最后本地提交并归档。
