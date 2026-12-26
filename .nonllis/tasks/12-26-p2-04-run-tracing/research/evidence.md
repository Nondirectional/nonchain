# P2-04 依据

- `chain/src/main/java/com/non/chain/trace/RecordingCallback.java:51-135` 直接保存提示、返回或工具属性。`Tracer.java:51-110,119-181` 支持线程作用域与显式父级。`InMemoryTraceStore.java:38-116` 以运行 ID 分组，访问顺序淘汰。`TraceSerializer.java:45-85` 处理属性 JSON。
- `chain/src/test/java/com/non/chain/agent/AgentTraceParallelToolTest.java:67-145` 覆盖跨线程工具的共同父级。`chain/src/test/java/com/non/chain/trace/InMemoryTraceStoreTest.java:20-149` 要求同一运行并发记录、最近访问与容量边界。改为本次运行并发收集、结束后整棵树一次写入。
- `nonchain-agent/src/main/java/io/github/nondirectional/nonchain/agent/` 中 `Run.java:40-56` 目前只向正文接收者交付文本，`RunEvents.java:16-39` 向运行级订阅者保存并回放所有进度。敏感回调需独立处理。`RunEngine.java:22-39` 负责唯一终态，`StepExecutor.java:19-31` 和 `ToolDispatcher.java:24-50` 分别拥有模型和工具实际分发点。
- `docs/examples/target-api-1.0.md:140` 明确跨租户不能读取 Trace。`.nonllis/spec/execution.md` 的错误标记和作用域恢复在 1.0 继续保留，原始异常改为仅供非私密运行的显式诊断。
- `chain/src/test/java/com/non/chain/trace/TraceSerializationTest.java:52-166` 涵盖稳定编码、数字、布尔、消息结构、空属性和错误。`agent/AgentTest.java:480-499` 要求区分思考与正文，`MessageTest.java:17-33` 允许缺省通知类型。1.0 的公开导出保留错误类别，不复制原始异常。
