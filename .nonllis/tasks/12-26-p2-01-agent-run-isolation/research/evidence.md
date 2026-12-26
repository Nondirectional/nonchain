# P2-01 依据

- `chain/src/main/java/com/non/chain/agent/Agent.java:72-133,165-193,369-403` 把模型、工具、拦截器和循环集中在同一对象。普通步数和收尾额度默认分别为 10 和 3。`chain/src/test/java/com/non/chain/agent/AgentTest.java:407-417` 验证默认配置的直接回答。
- `chain/src/main/java/com/non/chain/agent/AgentRunContext.java:66-105` 提供宿主身份并隐藏标识。目标路线图 `docs/overview/refactor-1.0.md:223-227` 按租户、用户、Agent 和会话定位，故 1.0 由宿主提供明确的租户、用户和会话标识，Agent 名称来自定义。
- `nonchain-model/src/main/java/io/github/nondirectional/nonchain/model/ModelRequest.java:15-54` 有不可变消息、私密标记和实时取消。`nonchain-testkit/src/main/java/io/github/nondirectional/nonchain/testkit/ScriptedChatModel.java:79-95,137-145` 在锁外调用响应处理器，适合用屏障证明两个请求同时进入模型。
- `.nonllis/spec/execution.md` 要求保留模型窗口和运行标识。`.nonllis/spec/agent-run-context.md` 要求身份来自宿主并避免公开诊断泄露。旧入口兼容与 0.x 字段默认值以 1.0 破坏性重构路线图为准。
