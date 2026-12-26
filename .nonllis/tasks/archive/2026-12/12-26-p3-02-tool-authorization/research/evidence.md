# 现状与迁移依据

- `nonchain-agent/src/main/java/io/github/nondirectional/nonchain/agent/AgentRuntime.java:19-27` 的引擎还使用 `ToolDispatcher.NONE`。`StepExecutor.java:22-27,51-54` 每轮已有发现与分发点，`ToolDispatcher.java:23-82` 有取消、顺序、事件和 Trace 收尾。现有流程缺少宿主授权和目标检查。
- 同目录 `Tool.java` 已统一注解和强类型参数。`RunRequest.java:13-49` 持有身份与输入，`ToolContext.java` 由运行创建。模型模块 `OutputJson.java` 解析单个 JSON 值并检测重复键，`ToolParameters.java` 按宿主业务记录绑定。
- `chain/src/test/java/com/non/chain/agent/AgentRunContextTest.java:54-99` 要求同名键不等价、句柄不可泄漏。`chain/src/test/java/com/non/chain/agent/ToolAuthorizationTest.java:46-232,266-284,327-396` 覆盖发现拒绝、参数撤权、异常私密性、伪造身份、绕过与回调时撤权。
- `.nonllis/spec/agent-run-context.md:11-28` 规定权限求交、出错默认拒绝和信任边界。`docs/overview/module-boundaries-1.0.md:67,107` 规定执行归 Agent、模型只看授权后的 Schema。
