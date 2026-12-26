# P2-02 依据

- `chain/src/main/java/com/non/chain/agent/Agent.java:390-455,660-706` 在每轮前校验、处理收尾指令与工具回填。`chain/src/test/java/com/non/chain/agent/SubAgentAdvancedTest.java:87-140` 覆盖收尾成功、耗尽以及零收尾。1.0 的硬截断也要保留结构化终态。
- `nonchain-agent/src/main/java/io/github/nondirectional/nonchain/agent/` 下 `RunEngine.java:9-26` 目前只执行一次，`StepExecutor.java:13-62` 构造单次消息并复核隐私与取消，`RunState.java:15-42` 保存窗口、用量和步骤。P2-02 需要把消息进度移到单次运行作用域，将结束分支集中。
- `nonchain-testkit/src/main/java/io/github/nondirectional/nonchain/testkit/FakeTool.java:17-40` 提供带计数的工具，`ScriptedChatModel.java:117-151` 可控制正文、工具、用量、实际流式路径和中途异常。`chain/src/test/java/com/non/chain/agent/AgentTest.java:407-471,524-535` 验证默认行为和流式工具调用。旧行为清单中 P2-02 共 15 行，分别对应 8 项循环与 7 项终止约束。
