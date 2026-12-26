# 调度与回归依据

- `nonchain-agent/src/main/java/io/github/nondirectional/nonchain/agent/ToolDispatcher.java:33-111` 现有快照仅串行遍历。单项执行已统一检查、事件和 Trace，保持此路径可避免不同模式下拦截次序不一致。
- 同目录 `StepExecutor.java:22-54` 在模型返回后同步等待动作组，`Step.java:12-27` 校验数量和 ID 顺序。`RunState.java` 仅由推进运行的线程更新，不能让完成较早的工具先写历史。
- `RunControl.java` 原来只识别运行线程的自等待。`RunEvents.java` 的订阅游标可能在一个工作线程上交付另一项的通知。`RunRecorder.java` 已支持显式父 ID 以及并发收集。
- `chain/src/test/java/com/non/chain/agent/AgentTest.java:174-296` 覆盖并行配对、局部失败与串行。该目录下 `ToolAuthorizationTest.java:286-325` 和 `ToolInterceptorTest.java:192-214` 还要检查单项通知顺序和有序拦截。旧的固定回调线程与批次按迁移清单取消。
- 用同一次运行的两个工具作用域 11 与 12 交错发布开始事件，阻塞首个监听器直到第二次发布返回。现有订阅游标在第一线程排空队列，两次都读到 11。测试要断言第二个事件不能把另一项的追踪位置当成自己的当前位置，回放也不继承调用方的作用域。
