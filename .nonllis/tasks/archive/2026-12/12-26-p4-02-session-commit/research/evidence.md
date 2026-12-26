# 必需追加和持久化边界

- `docs/overview/refactor-1.0.md:42,210-225,247-253` 规定真实交互与工作上下文分离。按完整键和预期版本原子追加。在答案已经生成、必需写入遭遇冲突时不能提前报告成功，也不能重放整个运行。
- `docs/examples/target-api-1.0.md:116-140` 指出同名会话各自持有版本，冲突不能触发工具重复执行。`docs/overview/module-boundaries-1.0.md:54-58` 要求会话协议归 Agent，数据库驱动和连接由外部宿主管理。
- 迁移表 `docs/overview/test-migration-1.0.csv:51-52,54-55,107,354-355,368-379` 共 19 条。旧 `AgentMemoryTest` 覆盖多轮、系统指令和工具组。`AgentTraceTest` 覆盖写入异常和运行 ID。`MessageSerializerTest` 的文本、工具、多模态断言需在 1.0 的新格式对照验证。旧消息中的系统角色由配置提供，实际入库需明确拒绝。
- 1.0 的 `TraceCodec` 已使用 jackson-core 进行有界流式读写，拒绝重复字段并净化解析错误。会话含原始交互，不使用 Trace 的脱敏正文作恢复来源。
- `chain/src/test/java/com/non/chain/agent/AgentTraceTest.java:363-397` 的旧断言要求抛出原始异常并将故障原文存入 Trace。当前迁移表已明确改为失败终态与运行 ID，继续验证模型成功和根节点失败，原异常只给获准的诊断接收者。旧 `AgentMemoryTest.java:80-136,160-218` 要求二次请求读回历史，每批按用户、含工具调用的助手、工具回执与答案排序。
- 旧 `memory/MessageSerializerTest.java:18-135` 明确验证小写角色、content、toolCallId、toolCalls、完整参数与多模态顺序。模型层 ContentPart 同时允许 ImageUrlPart 和 ImagePart。旧 imageUrl 保留 URL 引用并禁止编解码时读取网络资源，内联图片独立使用媒体类型与字节。无版本的三个反序列化输入和可见性缺失的旧记录不能被默许。参考迁移表第 383 行 P7-04 的显式来源校验要求，登记实际差异并保留对应消息结构的正向往返。
- P4-01 已用 `Run.owned` 复核键并保留原始宿主身份，`RunState.initialize` 组装指令、历史和请求。P4-02 从真实输入和完整回执另外收集本次追加批次，在 `RunEngine` 接受答案后提交。当前 `RunRecorder.Span.modelResponse` 遍历原始请求。若后续运行获准录制就重新提交旧运行的私密历史到策略回调，容易把旧正文跨次暴露，因此应按初始历史位置过滤，保留实际请求条数。
