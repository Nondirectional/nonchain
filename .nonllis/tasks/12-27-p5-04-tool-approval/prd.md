# P5-04 敏感工具的人工审批与运行恢复

Tier: large

## Goal

让宿主在敏感工具执行前审批本次动作，批准后由原运行复核并至多执行一次，拒绝、撤权或取消时阻止尚未开始的操作。

## Requirements

- 对应 `docs/overview/refactor-1.0.md:54,178–188,201–206,223,252`、`docs/examples/target-api-1.0.md:167–189` 和 `docs/overview/module-boundaries-1.0.md:22,106`。实现 1.0 Agent 的进程内审批。保留 0.x、既有授权策略、单层委派、并发上限、工具回执和会话格式。排除审批 UI、真实发信、跨进程断点恢复、通用重试和 P6 工作流。
- 在 `Tool.java:76–105,124–131,170–194`、`ToolDef.java:11–22` 和 `AgentRuntime.java:29–39,185–219` 支持显式标记需审批的工具和宿主异步审批渠道。普通工具与注解工具行为一致。未标记工具维持原行为，标记后缺少审批渠道时拒绝执行。审批与外部副作用记录独立配置。
- 在 `ToolExecutor.java:40–47,89–190,267–290`、`ToolDispatcher.java:60–112` 校验本轮发现范围、目标、原始及绑定参数、身份与运行归属。前置拦截通过后申请审批。批准只对这一项有效。恢复时、工具开始监听器返回后、外部操作意图写入后均须复核授权、参数和停止状态。使用模型层 `ToolParameters.java:34–37` 和 `ToolValues.java:140–149` 的同一套投影保留浮点符号。保留 `RunEffects.java:12–32,57–79` 的防重及结果未知处理。
- 沿用 `RunStatus.java:4–12` 和 `RunHandle.java:22–48`。在 `RunControl.java:37–71,110–177,195–205` 处理等待与并发退出。覆盖父子运行、并行工具、转向、取消、后台收集超时和同伴失败。对照 `ChildTask.java:42–62,224–254` 与 `BackgroundQueue.java:62–90`，不得留下阻塞在审批上的任务。
- 更新 Agent README、场景 08、路线图及适用规范。依据 `docs/overview/test-migration-1.0.md:64–69` 补充基线之外的测试，保留旧版 CSV 来源键和计数。使用本地脚本模型、可控审批渠道、假发信处理器和本地回环。

## Acceptance Criteria

- [x] 场景 08 能在同步、流式下执行。后台 writer 起草，只有父任务有权发信。等待时句柄显示 `WAITING_APPROVAL`，处理器和副作用记录均为零，转向可排队。原请求获批后只发一次，后续步骤使用完整工具组，模型不重跑已完成步骤，运行只发布一次终态。
- [x] 重复、并发、迟到、错配决定不能额外执行。不同运行、不同位置、复用模型调用 ID 或更换收件人、正文均不能沿用旧批准。审批期间实际参数变动时阻止执行，新动作重新申请。
- [x] 未授权、参数非法、前置拒绝不请求审批。人工拒绝、渠道缺失、异常、空结果或渠道自身取消均阻止执行。真实运行取消能独立结束未决等待且不依赖宿主完成审批。核对公开码、事件、Trace、诊断与会话，禁止泄露审批凭据及渠道私密信息。
- [x] 授权收窄、撤销原委派或失去已使用的草稿权限后不得发信。可在批准返回、工具开始和副作用记录期间分别撤权或取消。已登记未执行的操作保留 `NOT_STARTED`，结果未知时停止并交由宿主核实，预算退出和会话冲突不重放。
- [x] 并行等待可乱序决定，状态不会提前恢复，结果按原位置配对。父子取消、同伴失败、后台超时、运行时关闭及单线程宿主下无等待泄漏。未标记工具兼容。专项、全量、压力、独立消费、文档检查与独立只读评审通过。

## Plan

仓库根执行。下列 agent 命令统一为 `mvn -o -f nonchain-parent/pom.xml -pl :nonchain-agent -am -Dsurefire.failIfNoSpecifiedTests=false`。每片先补可失败的断言，再验证结果和副作用。

1. 30 分钟。工具声明、审批请求快照与决定归属，核对注解和链式配置。运行 `agent -Dtest=ApprovalDefinitionTest,ToolSchemaTest,ToolArgumentsTest,SideEffectDefinitionTest test`。
2. 40 分钟。单次审批、等待状态、批准与拒绝、渠道故障及取消。运行 `agent -Dtest=ToolApprovalTest,RunHandleTest,RunEventsTest,ToolInterceptorsTest test`。
3. 45 分钟。复核权限、参数变化、重复或错配决定、外部操作记录及会话恢复。运行 `agent -Dtest=ApprovalAuthorizationTest,ToolAuthorizationTest,SideEffect*Test,SessionCommitTest test`。
4. 40 分钟。并行等待、停止信号、名额释放和借用执行器。运行 `agent -Dtest=ApprovalConcurrencyTest,ParallelToolsTest,ResourceOwnershipTest,RunTerminationTest test`。
5. 45 分钟。父子授权、发信场景、超时与隐私。运行 `agent -Dtest=DelegatedApprovalTest,ApprovalPrivacyTest,Delegation*Test,Background*Test,Child*Test,ToolPrivacyTest test` 及 `mvn -o -f nonchain-parent/pom.xml -pl :integration-tests -am clean test`。
6. 40 分钟。文档、示例、全量与压力复验。运行 `mvn -o -f nonchain-parent/pom.xml clean verify`、JDK 11/17/21 的 `mvn -o clean verify`、`mvn -o -pl chain -Dtest='Agent*Test,Graph*Test,State*Test' test`、`javac --release 21 -Xlint:all -Werror`、`jdeps`、独立 BOM 消费、重复并发测试及 `git diff --check`。独立只读评审通过后完成规范判断，有变更则复验和独立复审，再本地提交归档。
