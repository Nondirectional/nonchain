# 实现依据

- `nonchain-model/src/main/java/io/github/nondirectional/nonchain/model/ToolSchema.java:5-18` 已将工具描述同执行分开。`OutputShape.java:19-75,103-135` 统一字段树、类型深度与记录构造器，`OutputBinding.java:15-85` 绑定列表、数组与标量。`nonchain-model/src/test/java/io/github/nondirectional/nonchain/model/StructuredSchemaTest.java:53-64` 明确拒绝动态映射和不安全类型。
- `nonchain-agent/src/main/java/io/github/nondirectional/nonchain/agent/AgentSpec.java:8-25,51-83` 目前只有名称、指令、模型与步数。`AgentRuntime.java` 的引擎固定使用 `ToolDispatcher.NONE`，尚未向外开放执行能力。
- `chain/src/test/java/com/non/chain/agent/AgentRunContextTest.java:140-193` 要求显式注入宿主上下文并排除模型参数。`chain/src/test/java/com/non/chain/tool/ToolRegistryTest.java:31-49,143-212,240-275` 覆盖标量、数组、列表、映射与集合的行为。1.0 以输入 record 替代旧注册链和逐个标注方法参数。
- `docs/overview/test-migration-1.0.csv:61-62,453,461-466` 指向 `nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ToolSchemaTest.java`。本项验证定义、绑定和无公开旁路，下一项再接入授权。
- `22c377b` 的 `ToolRegistryTest.java:151,184-192` 使用 `List<Integer>` 并断言 `items.type=number`。本项保留原输入类型和数组结构，第 461 行按 `docs/overview/test-migration-1.0.md:19-21` 登记新的整数约束。
