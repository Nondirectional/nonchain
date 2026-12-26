# P3-04 统一串行与并行工具调度

Tier: large

## Goal

同轮工具调用能在指定上限内并行执行，同一套校验、授权、拦截和追踪保持有效，模型按原顺序收到完整的配对结果。

## Requirements

- 按 `docs/overview/refactor-1.0.md:36,201-204` 与 `docs/examples/target-api-1.0.md:93-112` 接入 `AgentRuntime.Builder.maxParallelTools(int)`。默认一项，按每次运行的一组调用限制并行度。拒绝非正数。串行和并行共用 `ToolDispatcher.Snapshot.executeOne`。
- 在实际工作线程上调用同一个准备和处理入口。排队期间撤权或取消的任务不能调用业务处理器。按原位置收集成功、拒绝、失败和取消的结果，完成整组才推进模型或结束。一个普通失败、拒绝或拦截不会取消其余操作。
- 保持运行句柄、事件回放、取消、宿主线程资源与 Trace 作用域约束。允许不同动作交错，保证同一动作起止顺序和位置。不能因运行占用借入池的唯一线程而无法启动工具，也不能允许工具工作线程等待自己所在的运行。
- 按 `docs/overview/test-migration-1.0.csv:77-79,152,162` 核对五个原行为，新增 `ParallelToolsTest`，更新 Agent 说明和路线图。排除 Skill、真实委派、会话存储、重试、工具超时接口、0.x 和厂商协议。

## Acceptance Criteria

- [x] 线程屏障证明真实重叠、限制生效及乱序完成。串行、流式和并行保留相同的逐项语义和整组 ID 顺序，局部错误与拒绝不阻断其余调用。
- [x] 准备、授权与拦截在当前运行的身份和资源下执行，排队撤权和取消时未获准处理器零调用。每个已开始的调用只有一对起止通知，整次运行只有一个终态。
- [x] 借用单线程池可复用，进度回放、Trace 父节点、位置和作用域正确。调用者等待所有工作结束才得到终态，没有遗留任务或工作线程自等待。
- [x] 五条迁移、示例、严格编译、压力、依赖、1.0 与 JDK 11/17/21 根构建、旧执行回归和差异检查通过。

## Plan

1. 35 分钟内接入运行时配置与有界分发，在 `mvn -o -f nonchain-parent/pom.xml -pl :nonchain-agent -am clean test` 中验证串行、并行、原序和数量上限。
2. 40 分钟内完善取消、授权、失败与自等待防护，复跑 `ParallelToolsTest`、`RunHandleTest` 和 `ToolInterceptorsTest`。
3. 40 分钟内验证事件和跟踪归属、并发用户、单线程宿主和压力脚本，重复上述 Agent 构建。
4. 40 分钟内更新说明和路线图，运行 `mvn -o -f nonchain-parent/pom.xml clean verify`、隔离根构建、示例、严格编译、依赖和迁移检查，交独立评审。
