# Nonchain 1.0 模块边界与升级影响

**宿主已有 `ChatModel` 实现时，调用模型只需引入 `nonchain-model`。** 应用自己连接 OpenAI 兼容端点时，选 `nonchain-openai`。需要工具循环、会话或委派时，选 `nonchain-agent`。

本文按[重构路线图](refactor-1.0.md#模块与依赖方向)说明 1.0 的模块边界。用 [十个 Java 入口](../../examples/quickstarts/README.md)验证依赖和运行结果，升级时请看[迁移清单](#从-0x-升级)。

## 从十个场景选模块

图表中的模块名都省略了 `nonchain-` 前缀。按[目标 API 示例](../examples/target-api-1.0.md)给出的前提，直接依赖是应用需要声明的最小集合，传递依赖是随之引入的其他仓库内模块。宿主已经提供的实现无需重复引入。若应用自行创建具体实现，再加对应的适配器。

场景 04–08 都由宿主提供模型、身份和权限策略。凭据与资源归属由宿主校验，用户消息和模型参数不能授予权限。

| 场景 | 直接依赖 | 传递依赖 | 宿主提供或选择 |
| --- | --- | --- | --- |
| [01 最小模型调用](../examples/target-api-1.0.md#01-最小模型调用) | `openai` | `model`、`core` | 端点、密钥和模型名。这里由应用创建兼容客户端。 |
| [02 流式多模态对话](../examples/target-api-1.0.md#02-流式多模态对话) | `model` | `core` | 支持图片与流式响应的 `ChatModel`、图片字节和增量监听器。 |
| [03 强类型结构化输出](../examples/target-api-1.0.md#03-强类型结构化输出) | `model` | `core` | 支持结构化输出的 `ChatModel` 和业务记录类型。 |
| [04 单 Agent 工具循环](../examples/target-api-1.0.md#04-单-agent-工具循环) | `agent` | `model`、`core` | 能调用工具的模型、天气处理器、已认证身份和授权策略。 |
| [05 并行工具与 Skill](../examples/target-api-1.0.md#05-并行工具与-skill) | `agent` | `model`、`core` | 天气、路况和发信处理器，按需加载的 Skill 与授权策略。 |
| [06 共享 Agent 的多用户会话](../examples/target-api-1.0.md#06-共享-agent-的多用户会话) | `agent` | `model`、`core` | 按身份隔离的会话存储、偏好读写和事件订阅。会话持久化可选 `jdbc`。 |
| [07 大文件读取与上下文压缩](../examples/target-api-1.0.md#07-大文件读取与上下文压缩) | `agent` | `model`、`core` | 受限文件读取、会话存储、摘要器和估算器。估算可选 `jtokkit`。 |
| [08 子代理委派与审批](../examples/target-api-1.0.md#08-子代理委派与审批) | `agent` | `model`、`core` | 委派目标、权限策略、审批渠道和发信处理器。 |
| [09 类型安全工作流](../examples/target-api-1.0.md#09-类型安全工作流) | `workflow` | `core` | 业务状态、节点函数和路由条件。此流程无需模型。 |
| [10 文档入库与 RAG 问答](../examples/target-api-1.0.md#10-文档入库与-rag-问答) | `document`、`rag` | `model`、`core` | 源文档、向量模型、授权范围内的索引、重排器和回答模型。后端可选 `elasticsearch`。 |

以场景 07 为例。使用 OpenAI 兼容端点、jtokkit 和数据库会话存储，应用可直接选择 `agent`、`openai`、`jtokkit` 和 `jdbc`，另配数据库驱动。换用宿主已有的估算器后，可以移除 `jtokkit`，预算判断仍由 `agent` 执行。

## 仓库内依赖图

箭头从使用方指向它直接依赖的模块。例如 `jdbc → agent` 表示存储适配器实现 Agent 定义的存储契约。图中保留 `agent → core`，因为 Agent 直接使用运行标识和取消信号。应用、外部 SDK、数据库驱动和 Maven 父子关系不画入图中。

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

| 模块 | 直接依赖 | 负责的类型与行为 |
| --- | --- | --- |
| `core` | 无 | 运行标识 `RunId` 和取消信号 `CancellationToken`，只依赖 JDK |
| `model` | `core` | 消息、模型能力、请求和响应、增量、工具 Schema、Embedding 和 Token 估算协议 |
| `workflow` | `core` | 类型化状态、节点、条件路由、快照和工作流结果 |
| `document` | `core` | 文档读取、OCR、清洗、基础切分和来源位置 |
| `agent` | `model`、`core` | Agent 定义与执行、工具处理器、Skill、授权、委派、会话、上下文预算和遥测 |
| `rag` | `model` | 索引与检索契约、候选融合、重排、上下文扩展、回答和引用 |
| `openai` | `model` | OpenAI 兼容协议转换、厂商 SDK 及 DashScope、vLLM 差异 |
| `jtokkit` | `model` | 用 jtokkit 实现 Token 估算 |
| `jdbc` | `agent` | 持久化会话、运行记录和 Trace，复用 MySQL 与 PostgreSQL 的公共逻辑 |
| `elasticsearch` | `rag` | 实现索引写入、过滤、向量、BM25 和混合检索 |
| `testkit` | `model` | 脚本化模型、模拟工具调用与结果、事件序列和调用次数断言 |
| `bom` | 无 | 在 Maven `dependencyManagement` 中统一版本，导入它不会引入运行时类 |

按依赖先后可以分四批构建。第一批是 `core`，第二批是 `model`、`workflow`、`document`，第三批是 `agent`、`rag`、`openai`、`jtokkit`、`testkit`，最后是 `jdbc`、`elasticsearch`。`bom` 的版本管理独立于这条编译顺序。

## 检查模块边界

在仓库根目录使用 JDK 21、Maven 和 Python 3 运行以下命令。第二步只用 Python 标准库与 JDK 自带的 `jdeps`，应用运行时无需 Python。

```sh
mvn -B -ntp -Pcoverage clean verify
python3 scripts/verify-modules.py
python3 scripts/test_verify_modules.py
```

`coverage` 会为 11 个库生成 `target/site/jacoco/jacoco.xml`。日常开发也可用 `mvn clean verify` 省去覆盖率报告。[持续集成](../../.github/workflows/ci.yml)使用 `mvn -B -ntp -Pcoverage,release clean verify` 同时生成源码与 Javadoc 附件。除上述模块检查外，还会测试临时容器脚本和打包脚本，生成分发包并核验 SHA-256。本地打包与校验步骤见[从源码重建](release-1.0.md#从源码重建)。

根工程只聚合 [nonchain-parent](../../nonchain-parent/pom.xml)，安装时只写入父 POM、BOM 和各库。JDK 11 和 17 无法构建 1.0。

[检查脚本](../../scripts/verify-modules.py)先核对模块列表、BOM 和生产依赖，再读取打包后的类，核对包名、Java 21 字节码与引用方向。声明是可用的上限，例如 `document` 声明了 `core`，当前实现可以暂时不用它。测试范围的依赖不计入生产关系。

父 POM 的版本管理会传给 BOM，因此只有 BOM 声明库版本。五组示例都要纳入构建，示例安装和发布开关只通过 POM 属性配置。[回归用例](../../scripts/test_verify_modules.py)在内存中模拟额外的继承项、漏掉示例或覆盖安装开关，检查脚本必须拒绝这些改动。

公开签名通过 `jdeps --api-only -verbose:class -filter:none` 单独核对。例如 `model` 的解析器可在内部使用 Jackson，但不能在返回值的泛型参数中暴露 Jackson。`nonchain-openai` 允许注入宿主已有的 `OpenAIClient`，其他模块不公开该 SDK。新增库或调整依赖时，请一起核对上图、POM、检查脚本与实际消费应用的依赖树。

## 跨模块调用

- **模型与工具**　`model` 描述工具参数和调用 ID，`agent` 持有处理器。每轮只把授权后的 Schema 交给模型，执行前再按身份、目标和参数复核。`openai` 负责转换 SDK 类型。厂商 SDK 类型只出现在适配模块中，`model` 的公开类型也不引用 Agent。
- **工作流与 Agent**　应用在节点中调用 `AgentRuntime`，把 `RunResult` 映射为业务状态，再交给 `Workflow<S>` 路由。应用同时引入 `workflow` 和 `agent`，工作流引擎保持独立。[组合测试](../../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/WorkflowAgentTraceTest.java)按工作流运行 ID、节点步号和委派位置关联父子记录。
- **文档与检索**　场景 10 由应用把文档 ID、版本和段落列表交给索引流程，引用可按段落序号定位。需要语义切分时，应用把解析结果与模型调用组合起来，基础解析无需加载模型。远端重排时，应用将候选文本交给评分服务，再按候选标识关联分数和引用。`SearchResult` 这类检索结果留在 `rag`，模型适配器无需依赖 `rag`。
- **测试与实现**　`testkit` 直接依赖 `model`，用于编写脚本化响应。上层测试以 Maven `test` 范围引入它，在测试侧绑定 `Tool.define` 并检查 `RunResult`。`core` 与 `model` 的单元测试用模块内样例。二者若反向引入 `testkit`，即使只用于测试也会形成构建环。

## 从 0.x 升级

以下按仓库基线 `f0e9d57` 对照。1.0 移除旧入口，不提供兼容层。直接替换 JAR 可能导致类或方法找不到。应用及自定义扩展需要按新 API 改写、重新编译并一起部署。

### 编译和部署

| 检查位置 | 现状和影响 | 升级动作 |
| --- | --- | --- |
| 开发机与构建 | 0.x 的根 POM 将 `source` 和 `target` 设为 11。1.0 以 Java 21 为基线，使用记录、密封类型、模式匹配和虚拟线程。 | 将构建工具链、IDE 项目 SDK 和编译目标统一到 Java 21。用 `mvn -version` 核对 Maven 所用 JDK，检查编译器的 `release` 设置。 |
| 持续集成 | 0.x 在 JDK 11、17、21 上验证，原有矩阵中的 11 和 17 无法构建 1.0。 | 使用 JDK 21 构建和测试应用与扩展，检查插件、注解处理器与测试工具。仍要支持 11 或 17 的应用先留在 0.x。 |
| 部署环境 | Java 11 或 17 的进程无法加载面向 Java 21 编译的类。 | 同步更新容器运行镜像、服务启动脚本和后台任务的 JVM。在实际运行环境执行 `java -version`，启动应用并跑通一个实际场景。 |

### 替换 Maven 依赖

0.x 的 `chain` 会带入 `openai-java`、`openai-java-client-okhttp` 和 `jtokkit`。迁移时检查应用有没有直接使用这些传递依赖。1.0 用 `nonchain-bom` 对齐版本，再按场景声明实际需要的模块。BOM 的导入方式为 `type=pom`、`scope=import`。

| 0.x 模块 | 1.0 的选择和影响 |
| --- | --- |
| `chain` | 按功能选择 `model`、`agent`、`workflow`、`document` 或 `rag`。按需添加 `openai`、`jtokkit`。应用若直接调用第三方 SDK，要自行声明该依赖。 |
| `chain-document` | 原来分布在 `chain` 和 `chain-document` 的 `DocumentReader` 与解析器归入 `document`。检查解析器与 OCR 运行环境。语义切分由应用另接模型。 |
| `chain-elasticsearch` | 改用 `elasticsearch`，由它引入 `rag`。使用其他后端时只需按检索契约接入。 |
| `chain-mysql`、`chain-postgres` | 改用 `jdbc`，宿主提供相应驱动和数据源，检查会话追加与 Trace 存储。 |
| `chain-example` | 按[示例目录](../../examples/quickstarts/README.md)选用应用需要的模块。示例本身不作为库安装或发布。 |

### 改写调用和扩展

| 0.x 入口 | 1.0 入口与迁移动作 |
| --- | --- |
| `LLM.chat`、`streamChat` 共 16 个重载，`ChatChunk`、`ChatResult` | 简单文本用 `ChatModel.chat`。需要控制消息或参数时构造 `ModelRequest`，由 `generate` 或 `stream` 返回 `ModelResponse`。增量用于展示，最终响应提供停止原因、工具调用和用量。未知用量保持未知。 |
| `OutputFormat` 和自行解析 JSON 的代码 | 强类型场景用 `generate(prompt, Person.class)`。分开处理能力不支持、JSON 解析失败和字段校验失败。 |
| 自定义 `LLM`、`executeAgentRequest`、`OpenAICompatibleLLM`、`DashscopeLLM`、`VLLM` | 自定义模型按 `ChatModel` 实现能力描述和同步、流式请求。兼容端点由 `openai` 配置。把温度、输出上限等单次参数放进请求，避免并发改写共享模型。 |
| `EmbeddingModel`、`OpenAICompatibleEmbeddingModel` | 向量模型协议归入 `model`，兼容端点的实现归入 `openai`。更换模型时核对向量维度和已有索引。 |
| `Agent.run`、`runWithContext`、`AgentRunContext` | 共享 `AgentSpec` 和 `AgentRuntime`。每次用宿主验证的身份、资源、会话和输入构造 `RunRequest`，用 `run` 同步执行，或用 `start` 在调度前绑定进度监听器并获取句柄。两个入口都由 `onText` 或 `onThinking` 启用[模型流式传输](architecture.md#调度传输与观察)。 |
| `Agent.steer`、`SkillRegistry`、`SubAgentDefinition` | 在 `AgentSpec` 声明 Skill 和委派目标。转向、取消和等待使用本次 `start` 返回的 `RunHandle`。子任务启动和结果交付前重新检查权限。 |
| Agent 返回的 `ChatResult`、`AgentEvent.Complete`、`Message.note` | 以 `RunResult.status()` 区分完成、取消、失败、步数耗尽和预算耗尽。等待审批时通过 `RunHandle.status()` 观察 `WAITING_APPROVAL`，`RunResult` 只表示终态。通过 `RunRequest.Builder.onNotice` 单独接收 `RunNotice`。`RunEvent` 仅提供可回放的进度与终态。仅在必需的会话写入完成后报告成功。 |
| `Tool.toFunctionDefinition()`、`ToolRegistry.execute` 和字符串结果 | 迁移到框架 Schema、`Tool.define` 或注解绑定。自定义处理器从宿主上下文取得身份。模型参数中的同名字段不参与身份认证。按 `ToolResult` 区分成功、拒绝、失败和取消，拒绝不重试。 |
| `JtokkitTokenizer`、`TokenMeasure`、`TokenBudget` | 宿主选择估算器，使用 `jtokkit` 时显式引入该适配器。按 Token 切分文档时，由应用组合计量和切分。启用预算后，`agent` 每轮计算消息和工具 Schema 的开销并预留输出空间，窗口未知或估算失败时停止发送。 |
| `ChatMemoryStore.getMessages/updateMessages`、`TraceStore` | 按租户、用户、Agent、会话确定归属。用 `SessionStore.load` 读取快照，向 `append` 传入预期版本和新增记录。发生冲突时只处理未提交的变更，避免重做工具操作。Agent 的 Trace 默认关闭。显式选择 `Telemetry.metadata(store)` 后按会话和运行 ID 查询元数据。 |
| `Graph.run(State)`、`State.put/get` | 用 `Workflow<S>` 和不可变业务状态替换字符串键。将条件边改为类型化路由，失败时从结果获取节点名和运行 ID。 |
| `LlmDocumentSplitter`、`SemanticSplitter`、`KnowledgeStore`、`Reranker`、`OpenAICompatibleReranker` | 应用串联文档与模型。重复导入同一版本时，按来源、版本和片段位置去重。用 `RagPipeline` 分开配置候选数和最终条数，读取引用并处理 `NO_MATCH`。 |

### 处理旧数据

升级前分别盘点会话、长期记忆、Trace 和检索索引，保留可回退的导出副本。旧的 `conversationId` 可能不足以证明租户、用户和 Agent 归属。归属不明的记录先隔离，禁止按同名会话自动合并。旧索引如果缺少来源、版本或片段位置，需要从可追溯的原文补齐或重建。

旧表、消息和索引需逐项核对。按[迁移指南](../migrations/upgrade-1.0.md)在独立目标试迁移，确认可见性、归属、版本和回退方案后再切换。
