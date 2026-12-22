# Nonchain TODO

基于 [0.11.1](CHANGELOG.md) 整理。优先修复影响首次使用和运行结果的问题，再补齐常用开发能力。低优先级列出可选方向，按实际需求选做。

## 高优先级 · 修复现有行为

- [ ] **修复首次对话示例。** [README](README.md#首次对话) 和[快速开始](docs/overview/getting-started.md) 都调用了不存在的 `getContent()`。改用 [`ChatResult.content()`](chain/src/main/java/com/non/chain/ChatResult.java)，在快速开始中补齐 `LLM` 导入，确保两个示例在 Java 11 下都能编译。
- [ ] **避免解析文档时丢失正文。** [HTML 解析器](chain-document/src/main/java/com/non/chain/document/html/HtmlDocumentReader.java) 会跳过 `<p>` 和 `<div>` 内的文本，[Markdown 解析器](chain-document/src/main/java/com/non/chain/document/markdown/MarkdownDocumentReader.java) 会漏掉列表和引用。用混合样本验证解析结果按原顺序保留每段正文，且没有重复。
- [ ] **统一 Agent 返回的上下文窗口。** [Agent](chain/src/main/java/com/non/chain/agent/Agent.java) 只在开启 Trace 时回填 `contextWindow`。模型声明窗口为 8192 时，无论是否开启 Trace，同步和流式调用都应返回 8192。未声明时应返回 `-1`。
- [ ] **修正失败链路的状态。** Agent 和 [Graph](chain/src/main/java/com/non/chain/flow/Graph.java) 抛出异常时，根 span 仍可能被[记录为成功](chain/src/main/java/com/non/chain/trace/Tracer.java)。模拟模型调用失败、节点抛错，确认对应的 `agent_run` 或 `graph_run` 为 `error`，并能从原异常取回 `runtimeId`。
- [ ] **明确工作流快照的复制范围。** [工作流文档](docs/graph/workflow.md) 承诺深拷贝，但 [State](chain/src/main/java/com/non/chain/flow/State.java) 只复制外层容器。用后续节点修改嵌套列表的用例验证事件与历史记录的值，让文档、实现和测试对可变对象的处理一致。
- [ ] **限制图工作流的循环步数。** 当前路由可以反复指向同一节点，执行历史会持续增长。支持配置步数上限，用自循环验证超限后停止并报告所在节点，用正常退出的循环验证不会提前终止。

## 中优先级 · 补齐常用能力和测试

### 模型调用

- [ ] **复用 Prompt 模板。** 支持具名变量替换和占位符转义。验证同一模板能用不同参数重复渲染，漏传参数时指出变量名。
- [ ] **把结构化输出解析为 Java 对象。** 在 [`OutputFormat.JSON_OBJECT`](docs/llm/structured-output.md) 之上提供 `OutputParser<T>`。用嵌套对象验证字段映射，区分非法 JSON 和字段类型不匹配。
- [ ] **配置超时与重试。** [OpenAI 兼容客户端](docs/llm/openai-compatible-llm.md) 目前使用固定超时。将底层 SDK 的重试计入总次数，用模拟服务验证 429 和超时不超过重试上限、参数错误不重试、流式输出不重复。
- [ ] **提供请求前的 Token 预算检查。** 复用已有的 `JtokkitTokenizer` 和窗口元数据，估算消息与工具定义的用量并预留输出空间。验证预算内正常发送、超限时给出明确提示、窗口未知时不误拦截。

### 文档入库与检索

- [ ] **简化文档入库。** 串联解析、清洗、切分、批量向量化和 `KnowledgeStore` 写入。用同一文档重复导入两次，验证片段不重复，并能按来源和序号定位原文。
- [ ] **补全 RAG 问答流程。** [GraphKnowledgeExample](chain-example/src/main/java/com/non/chain/example/GraphKnowledgeExample.java) 目前只打印检索到的上下文。封装检索、拼接上下文和调用 LLM 的流程，示例能返回答案和来源，并展示无命中时的处理。
- [ ] **扩大重排序的候选范围。** [检索模块](chain-elasticsearch/src/main/java/com/non/chain/knowledge/elasticsearch/ElasticsearchKnowledgeStore.java) 在重排序前已将结果限制为 `size` 条。分开设置候选数和返回数。用 10 条候选做测试，让重排序器给原第 4 名最高分，验证最终返回 3 条且该片段排在首位。
- [ ] **校正混合检索文档。** [文档](docs/elasticsearch/hybrid-retrieval.md) 写的是 Elasticsearch 原生融合，[实现](chain-elasticsearch/src/main/java/com/non/chain/knowledge/elasticsearch/HybridRetriever.java) 在 Java 端合并两路结果。更新文档和示例的环境要求，说明 RRF 和 Linear 的实际执行位置与参数。
- [ ] **补充 Elasticsearch 自动化测试。** [检索模块](chain-elasticsearch/) 目前没有测试。用固定数据验证向量、BM25、混合检索及元数据过滤，覆盖无命中和跨知识库隔离，让 [CI](.github/workflows/ci.yml) 报告该模块的测试结果。

### 回调、存储与开发文档

- [ ] **补齐 Agent 回调中的 Token 用量。** Agent 构造 [`LlmCompleteEvent`](chain/src/main/java/com/non/chain/callback/event/LlmCompleteEvent.java) 时将用量传为 `null`。用带统计数据的模型响应验证回调与 `ChatResult.tokenUsage()` 一致，模型未返回用量时保持为空。
- [ ] **允许控制 Trace 记录的内容。** 开启录制后会采集消息、工具参数、结果和节点状态。提供按字段省略或脱敏的选项，用测试标记验证存储和导出的 JSON 都不含被过滤的原文。
- [ ] **验证真实数据库上的持久化。** [MySQL](chain-mysql/) 和 [PostgreSQL](chain-postgres/) 模块现有测试使用 H2。在两种数据库上分别执行随模块提供的建表脚本，验证对话记忆和 Trace 的写入、更新与读回。
- [ ] **同步示例和文档索引。** [快速开始](docs/overview/getting-started.md) 仍写有 20 个示例，[示例索引](docs/examples/overview.md) 已列出 34 个。统一引用示例索引，并验证 [llms.txt](llms.txt) 能找到 OpenAI 兼容和 vLLM 两篇文档。

## 低优先级 · 可选扩展

- [ ] **限流与备用模型。** 验证并发请求遵守配置的速率上限，主模型持续不可用时能切换到备用模型并记录实际调用的模型。
- [ ] **响应缓存。** 提供可关闭、有过期时间的缓存。验证相同请求可复用结果，不同模型、参数或租户之间互不命中。
- [ ] **异步调用。** 为已有的同步与流式接口提供 `CompletableFuture` 或响应式适配，验证成功、异常和取消三条路径。
- [ ] **遥测导出。** 基于 `TraceStore` 接入 OpenTelemetry 或 LangSmith，验证导出后能还原父子关系、耗时与失败状态。
- [ ] **高层 Agent 模式。** 基于已有工具循环和 SubAgent，选取 ReAct、Plan-and-Execute 或多专家协作中的一种，提供可复现的执行步骤和失败退出示例。
- [ ] **扩展向量存储。** 按需求从 Milvus、Chroma、Redis 中选择后端，实现 `KnowledgeStore`，验证写入、检索和删除，说明不支持的检索能力。
- [ ] **扩展文档格式。** 为 CSV、Excel、PowerPoint 增加解析器。逐种用样例文件验证表格行列或幻灯片顺序，并保留来源信息。
- [ ] **从 URL 加载网页。** 复用 HTML 解析器生成 `ParsedDocument`，保留来源 URL，覆盖超时、重定向和响应过大的情况。

## 已完成

- [x] 多模型接入与流式输出，支持 DashScope、vLLM 和其他 OpenAI 兼容端点。
- [x] 对话记忆支持消息数窗口和 Token 窗口，可使用内存、MySQL 或 PostgreSQL 存储。
- [x] Elasticsearch 支持向量、BM25 和混合检索，已接入 Reranker 重排序。
- [x] Agent 支持工具循环、工具拦截器、SubAgent 前后台委派和 Skill 注入。
- [x] 统一回调和执行链路录制已可用，支持 JSON 序列化及内存、MySQL、PostgreSQL 存储。
