# P3-02 宿主资源与每轮工具授权

Tier: large

## Goal

同一个 Agent 可以并发服务多位用户，模型只能看到本轮可用工具和目标，处理器只能使用运行时提供的真实身份和资源。

## Requirements

- 按 `docs/overview/refactor-1.0.md:34,175-185,201-205,227` 和 `docs/examples/target-api-1.0.md:67-112` 接通 `AgentRuntime.builder().authorization(...)` 和 `AgentSpec` 目录。默认拒绝。每轮重新生成只读发现快照。调用前以真实身份、本轮允许集合、具体目标和本次参数复核。策略异常按固定公开码拒绝。
- `RunRequest` 接收类型安全的宿主资源，`ToolContext` 只按宿主持有的键提供资源。模型伪造的身份字段不能覆盖真实身份，也不能导致原本合法的无参调用丢失。敏感句柄、原始异常和策略诊断不写入公开结果、进度、Trace 和模型消息。
- 按 `docs/overview/test-migration-1.0.csv:58-60,145-149,151,153-154` 迁移 11 条到 `HostResourcesTest`、`ToolAuthorizationTest` 和 `ToolPrivacyTest`。支持显式目标枚举，检测目标伪造、撤权和发现失败。获准的准备回调后再次授权，若被撤权则不发布执行起止事件且处理器零调用。
- 用同一条执行路径验证阻塞、流式、多用户和回放。成功结果按声明输出文本或 JSON。新增拒绝事件只含安全元数据。更新文档及当前路线图条目。
- 排除 0.x、厂商 SDK、真实外部服务、真实子运行、Skill、生产并行调度和拦截链。后置拦截器无法改写拒绝的集成测试在 P3-03 补齐，子代理记录归属及控制在 P5 验证。

## Acceptance Criteria

- [x] 资源键按对象身份隔离，构建时验证类型，运行时读到的资源不随构建器后续修改改变。未授予资源时安全失败，句柄与身份不从模型参数或线程变量取得。
- [x] 发现快照、具体目标和执行权限同时满足才调用。隐藏名称、未授权的目标、准备回调期间的撤权和策略异常均阻断，处理器无副作用。新一轮按新权限发现。
- [x] 允许的处理器只执行一次，返回结果按调用 ID 回填。同步、流式与并发场景一致。受拒调用保留公开码，原始诊断、资源与拒绝参数不进入遥测。
- [x] 11 条迁移、示例、参数与授权压力、严格编译、依赖、旧执行路径、独立与 JDK 11/17/21 根构建和差异检查通过。

## Plan

1. 35 分钟内提供类型键、资源快照及原始参数的不可变视图，运行 `mvn -o -f nonchain-parent/pom.xml -pl :nonchain-agent -am clean test`。
2. 40 分钟内建立工具目录发现、业务目标筛选和身份约束，运行 `mvn -o -f nonchain-parent/pom.xml -pl :nonchain-agent -am clean test`，用 `ToolAuthorizationTest` 验证策略组合。
3. 40 分钟内接通实际调用和结果回填，再次运行上述命令，验证 `ToolPrivacyTest`、`RunEventsTest` 和旧工具回归。
4. 40 分钟内完善示例、并发测试和依赖验证，运行 `mvn -o -f nonchain-parent/pom.xml clean verify` 及隔离根构建，交独立评审。
