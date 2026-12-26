# P2-03 依据

- `chain/src/main/java/com/non/chain/agent/Agent.java:145-160` 使用后台专用队列，`chain/src/test/java/com/non/chain/agent/SubAgentAdvancedTest.java:147-159` 原先要求顶层转向抛异常。`docs/overview/test-migration-1.0.csv:112` 明确将该行为改为基于运行范围的控制。
- `nonchain-agent/src/main/java/io/github/nondirectional/nonchain/agent/` 下 `AgentRuntime.java:20-25` 只有同步入口。`Run.java:25-53` 负责单次启动及监听器，`RunEngine.java:22-82` 维护步骤和终态，`StepExecutor.java:19-31` 在发送前检查取消。将这些位置接到同一运行控制状态，避免增加第二个循环。
- `docs/examples/target-api-1.0.md:125-135,181-189` 要求共享定义、并发的同名会话、启动时绑定监听器及等待、取消和转向。P5-01 与 P5-02 才有实际父子调度，本次验证底层机制。
