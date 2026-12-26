# 现状证据

- `nonchain-agent/src/main/java/io/github/nondirectional/nonchain/agent/AgentRuntime.java:9-45` 的 `start` 总是新建虚拟线程，仅默认线程的未捕获异常回调能补发失败终态。尚无借用线程池、运行时关闭或异步并发上限。
- 同目录 `Run.java:67-83` 在完成前收束控制并保存追踪，`RunControl.java:89-111` 发布终态与完成等待。`RunEngine.java:21-30` 在当前线程安装和恢复追踪。工作异常由未捕获异常处理器恢复根作用域并完成等待。借用线程池后不能依赖池线程的异常处理器，调度任务本身应执行同一收尾逻辑并恢复外层上下文。
- `chain/src/test/java/com/non/chain/callback/ChainCallbackTest.java:343-360` 验证退出后的线程状态。1.0 的嵌套运行还必须保留合法外层作用域。迁移依据为 `docs/overview/test-migration-1.0.csv:175`。
- `providers/nonchain-openai/src/main/java/io/github/nondirectional/nonchain/openai/OpenAIClients.java:30-39,116-131` 已区分工厂创建与外部借用，`providers/nonchain-openai/src/test/java/io/github/nondirectional/nonchain/openai/ProviderBoundaryTest.java:167-186` 已覆盖关闭适配器后借入的客户端仍可调用。Agent 层缺少对共享模型与执行器一起复用的直接验收。
