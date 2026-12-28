# 审计对应的现有实现

- 诊断报告 `/home/non/.pi/audit-history/nonchain/2026-12-28-daily-audit.md` 基于当前 HEAD `c466e38`，确认 17 项发现。工作区的 `.gitignore`、规范索引、旧运行上下文规范和两个旧任务目录在本任务前已有改动。
- `OpenAICompatibleReranker.score` 用 `BodyHandlers.ofByteArray()` 同步收包；`EsTransport.exchange` 和 `ElasticsearchRecallTest` 已提供完整响应超时与取消的本地对照。
- `RunState.join`、`ContextAssembler.assemble` 把业务字符串交给 `StoredJson.write`；同一个字符串上限也用于读出。`SummaryCall` 与 `RunRecorder` 的降级仅作用于各自的摘要和录制路径。参考数据在每轮进入模型前由 `ContextSelection` 选择，委派回执已与原调用配对。
- `RunControl.await` 等待完成使用的是 `CompletableFuture.join()`。`AbstractChatModel.prepare` 本身数次检查取消，适配器 `OpenAICompatibleModel` 在请求编码完成后再检查。准备计数达到第二次本身不足以区分传输层检查。
- 报告把 `OutputShape` 归在工作流覆盖项下；类型实际位于 `nonchain-model`，回归可加在模型结构化输出测试中。
