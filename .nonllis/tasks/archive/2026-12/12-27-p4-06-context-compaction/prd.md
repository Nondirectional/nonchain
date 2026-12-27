# P4-06 按输入预算压缩工作上下文

Tier: large

## Goal

超限时按相关性裁剪资料、保留工具结果的首尾片段、增量摘要较早的完整交互，在不重放操作、不改写会话的前提下继续任务或有界退出。

## Requirements

- 按 `docs/overview/refactor-1.0.md:46,181-183,208-223,251` 和 `docs/examples/target-api-1.0.md:142-165`，在 AgentRuntime 上显式启用 ContextCompactor，依赖 TokenBudget。每次缩减都走 P4-05 的准备、完整计量和授权检查。未开启时保留原有行为。只作用于工作副本。
- 保留平台和 Agent 约束、当前用户原文、转向、收尾、Skill 位置、完整工具组及近期对话。用有界的压缩次数和摘要请求额度退出。摘要沿用来源和覆盖区间，不能被提升为可信指令。前一份摘要只和新增材料合并，失败不覆盖有效摘要。没有安全回取契约，禁止伪造文件指针。
- 摘要使用宿主明确选择的 ChatModel，工具集为空、私密、独立预检、受本次取消和调用配额限制，不递归压缩。累计真实用量，未知值保持未知。用安全事件和 Trace 记录压缩前后计量、耗时和结果，普通订阅者不能看到正文。
- 对照 `docs/overview/test-migration-1.0.csv:388-390,395-396,401-403,408-410` 迁移 11 项。在独立的旧历史工作副本窗口中按消息数或 Token 取最近内容，不把损坏的反序或孤立回执带入模型。继续严格校验正式 Transcript 和请求。改动限于 1.0 Agent、集成验证、说明、规范和路线图，不修改 0.x、在线服务、长期记忆或子代理。

## Acceptance Criteria

- [x] 上限内保持原文，超限按顺序缩减并重估。保留可信约束、完整调用组、最近完整轮次和本次输入。11 项窗口迁移有可执行断言。
- [x] 同步、流式连续两次压缩覆盖示例的 8100 → 4100、8400 → 7168，两个处理器各执行一次，成功提交仍可回放完整原文。仅新增资料和上一摘要参与第二次更新。
- [x] 摘要超限、异常、无效、无进展、配额不足、撤权和取消均有界停止。核对实际调用、累计用量、唯一终态、隐私标记及同名会话并发隔离。
- [x] 模块示例、严格编译、依赖、BOM 独立消费、隔离根回归、文档及迁移检查、独立只读评审通过。

## Plan

1. 35 分钟内实现独立历史窗口和 11 项迁移。用 `mvn -o -f nonchain-parent/pom.xml -pl :nonchain-agent -am -Dtest=ContextWindowTest -Dsurefire.failIfNoSpecifiedTests=false test` 验证。
2. 40 分钟内实现运行内工作副本、裁剪和精简，保留工具边界，复跑 Context、Skill 和预算测试。
3. 45 分钟内接入摘要预检、增量更新、调用和用量统计、事件及 Trace。用 `mvn -o -f nonchain-parent/pom.xml -pl :nonchain-agent -am clean test` 验证。
4. 40 分钟内补真实本机协议、异常和并发边界。用 `mvn -o -f nonchain-parent/pom.xml -pl :integration-tests -am clean test` 验证。
5. 40 分钟内核对文档、迁移和示例，执行 `mvn -o -f nonchain-parent/pom.xml clean verify`、隔离根构建、严格编译、消费及独立评审。修复后复验和独立复审。
