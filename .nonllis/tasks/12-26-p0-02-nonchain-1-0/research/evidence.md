# P0-02 取材与边界核对

以 `f0e9d57` 的 Maven 单仓库为准。`docs/overview/refactor-1.0.md:111-130` 给出 12 个目标模块，`docs/examples/target-api-1.0.md:10-239` 给出 10 个应用场景。以下 0.x 入口用于定位升级影响。

| 核对点 | 现有证据 | 对 1.0 设计的影响 |
| --- | --- | --- |
| 构建和依赖 | `pom.xml:38-50`、`.github/workflows/ci.yml:19-34`、`chain/pom.xml:16-32` | 6 个子模块用 Java 11 编译，CI 覆盖 11、17、21。`chain` 直接引入 OpenAI 客户端和 jtokkit。应用切换 JDK 与引入模块要分开检查。 |
| 模型与工具 | `provider/LLM.java:75-154`、`tool/Tool.java:44`、`tool/ToolRegistry.java:256-279` | 8 个同步与 8 个流式重载，模型另有 Agent 请求入口，工具返回 SDK 类型。需分开模型协议、工具执行和协议转换。 |
| 身份和结果 | `agent/Agent.java:165-219`、`agent/AgentRunContext.java:31-92`、`Message.java:98-119`、`ChatResult.java:60-102` | 区分模型响应、运行终态、界面通知。保留宿主身份、会话归属和动态授权。 |
| 状态与存储 | `flow/Graph.java:45-57`、`flow/State.java:145-177`、`memory/ChatMemoryStore.java:13-28`、`trace/TraceStore.java:19-29` | 工作流使用业务状态。按字符串会话名读写消息列表的实现需要重新核实归属、版本和写入冲突。 |
| 解析与检索 | `chain-document` 的 `document/splitter/LlmDocumentSplitter.java:13`、`SemanticSplitter.java:4`，以及 `knowledge/Reranker.java:21`、`knowledge/KnowledgeStore.java:5-19` | 模型切分由应用组合。候选列表、排序和引用由 RAG 持有，提供方无需认识检索结果类型。 |

省略的源码前缀为 `chain/src/main/java/com/non/chain/`，标明 `chain-document` 时切换模块。`chain-example/pom.xml:20-42` 显示示例直接依赖 `chain`、`chain-document`、`chain-elasticsearch` 和 jtokkit。`chain-mysql` 与 `chain-postgres` 分别提供存储实现。

当前测试中，`AbstractOpenAILLMStreamingToolCallTest.java:57`、`AgentContextConcurrencyTest.java:30` 和 `GraphTest.java:96` 分别覆盖提供方分片、并发隔离和条件路由。此处仅据此确认行为边界，测试去留与新位置由 P0-03 处理。

## 依赖图草案

箭头表示仓库内直接依赖。`agent` 直接使用 `core` 的标识与取消信号，同时依赖 `model` 的请求和响应。保留这条直接边，便于后续按源码实际引用声明 POM。`bom` 只管理版本，`testkit` 供上层测试使用。

```mermaid
flowchart LR
    workflow --> core
    document --> core
    model --> core
    agent --> core
    agent --> model
    jdbc --> agent
    openai --> model
    jtokkit --> model
    rag --> model
    elasticsearch --> rag
    testkit(["testkit"]) --> model
    bom(["bom · 仅管理版本"])
```

按图做拓扑排序，先构建 `core`，再构建 `model`、`workflow`、`document`。之后是 `agent`、`rag`、`openai`、`jtokkit`、`testkit`，最后是 `jdbc`、`elasticsearch`。`bom` 无运行依赖。下表从 P0-01 的最小依赖出发，计算应用额外得到的仓库内模块。

| 场景 | 应用选择 | 传递引入 |
| --- | --- | --- |
| 01 | `openai` | `model`、`core` |
| 02–03 | `model` | `core` |
| 04–08 | `agent` | `model`、`core` |
| 09 | `workflow` | `core` |
| 10 | `document`、`rag` | `model`、`core` |
