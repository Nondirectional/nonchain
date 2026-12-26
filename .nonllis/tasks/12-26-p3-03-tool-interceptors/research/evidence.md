# 迁移依据

- `nonchain-agent/src/main/java/io/github/nondirectional/nonchain/agent/ToolExecutor.java:26-78` 在 P3-02 已有目标和参数检查、准备回调与真正执行前的授权点，授权决策必须先于前置链且不能进入后置链。
- 同目录 `ToolDispatcher.java:50-108` 负责单次执行、取消、异常、事件与追踪。`ToolAction.java:16-23` 是序列化模型消息的边界，`RunRecorder.java:162-175` 只把成功动作内容交给录制策略。
- `chain/src/test/java/com/non/chain/agent/ToolInterceptorTest.java:52-258` 覆盖短路和放行、按顺序处理成功和失败、回调计数及异常。`ToolAuthorizationTest.java:77-116,327-370` 禁止在拒绝后改写结果或发起副作用。并行用例单独对应 P3-04。
- `chain/src/test/java/com/non/chain/tool/ToolRegistryTest.java:53-145` 的七种输入经 1.0 参数记录验证，`chain/src/test/java/com/non/chain/agent/AgentTest.java:335` 的错误反馈改为安全类型。1.0 的 `ToolCall` 不接受 null，缺失参数文本在 `ToolArguments.parse(null)` 边界另验。
