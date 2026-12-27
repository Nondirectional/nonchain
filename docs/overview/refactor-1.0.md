# Nonchain 1.0 重构路线图

## TODO List

按 P0 到 P7 的顺序推进，每次从第一项未完成的工作继续。保留条目编号，方便在任务和提交中引用。

每项验收通过后，在同一次变更中把该项的 `[ ]` 改为 `[x]`，在行尾附上测试、示例或提交链接。部分完成时保留空框，写明剩余工作。已有的 0.x 能力在 1.0 中迁移并验证后再勾选。

### P0 · 先确定用户怎么用

- [x] **P0-01** 为[十个目标场景](#p0-的十个目标场景)写出 API 示例，每个示例标明最小依赖、调用方式和预期结果。 [Java 21 示例](../examples/target-api-1.0.md)
- [x] **P0-02** 对照示例确认[模块边界](#模块与依赖方向)，画出无环依赖图，列出升级 Java 21 和删除旧 API 对使用者的影响。 [模块边界、依赖图与升级清单](module-boundaries-1.0.md)
- [x] **P0-03** 梳理现有测试，按保留行为、主动变更、淘汰旧入口分类，为每项保留行为指定新测试位置。 [测试迁移清单](test-migration-1.0.md)

### P1 · 模型与测试基础

- [x] **P1-01** 建立 Java 21 Maven 模块和 BOM，验证只引入模型接口的应用无需加载 Agent 或厂商 SDK。 [独立模型应用与依赖检查](../../examples/model-only/README.md)
- [x] **P1-02** 实现[模型协议](#模型协议)中的不可变配置、请求、响应和能力描述，验证并发请求的温度和输出上限互不影响。 [同步与流式并发隔离测试](../../nonchain-model/src/test/java/io/github/nondirectional/nonchain/model/RequestIsolationTest.java)
- [x] **P1-03** 建立 Testkit，用脚本化模型和假工具离线复现多轮回复、流式分片、用量和错误。 [离线模型与工具测试](../../nonchain-testkit/README.md)
- [x] **P1-04** 迁移 OpenAI 兼容、DashScope、vLLM 适配，验证多模态、工具调用分片合并和同步与流式结果一致。 [兼容端点与协议测试](../../providers/nonchain-openai/README.md)
- [x] **P1-05** 支持从 Java 类型生成 Schema 并解析结构化输出，分别验证非法 JSON、字段错误和能力不支持。 [Java 记录与结构化输出](../../nonchain-model/README.md)

### P2 · 一次运行的生命周期

- [x] **P2-01** 按[执行模型](#agent-执行模型)拆分 AgentSpec、AgentRuntime、Session、Run 和 Step，用同一份定义并发运行两个互不影响的请求。 [单次运行与并发隔离](../../nonchain-agent/README.md)
- [x] **P2-02** 统一同步和流式执行循环，验证正常完成、超出步数、预算耗尽、取消和失败都有唯一终态。 [终态与部分输出测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/RunTerminationTest.java)
- [x] **P2-03** 实现 RunHandle 的订阅、等待、查询、取消和转向，验证首个事件不丢失，取消后不启动新步骤。 [运行句柄与转向测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/RunHandleTest.java)
- [x] **P2-04** 分离正文输出、运行事件和 Trace，验证关闭录制仍有运行 ID，开关录制不改变结果和用量。 [运行事件与 Trace 权限](../../nonchain-agent/README.md#观察进度与记录-trace)
- [x] **P2-05** 明确线程池和客户端的所有权，验证单次运行结束后，宿主传入的资源仍能复用。 [资源所有权与复用测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ResourceOwnershipTest.java)

### P3 · 工具、授权与 Skill

- [x] **P3-01** 统一注解和[强类型工具定义](#工具skill-与子代理)，验证同一个工具生成等价 Schema，宿主上下文不出现在参数里。 [工具定义与宿主上下文测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ToolSchemaTest.java)
- [x] **P3-02** 接入宿主身份与资源，按轮生成工具快照，验证未发现的工具、伪造目标和已撤权调用均无法执行。 [按轮发现和撤权测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ToolAuthorizationTest.java)
- [x] **P3-03** 统一校验、拦截、调度和结构化结果，验证拒绝不会被拦截器改写，业务文本不会被误判为拒绝。 [工具拦截与结果测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ToolInterceptorsTest.java)
- [x] **P3-04** 复用同一执行逻辑处理串行和并行调用，验证乱序完成后仍按原调用顺序配对回填。 [并行调度与原序回填测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ParallelToolsTest.java)
- [x] **P3-05** 迁移 Skill 发现与注入，验证拒绝时不读取正文，允许时只向本次运行注入授权内容。 [Skill 激活和整组注入测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/SkillActivationTest.java)

### P4 · 会话、上下文与记忆

- [x] **P4-01** 按租户、用户、Agent、会话定位历史，验证两个用户使用相同外部会话名时数据隔离。 [会话加载和隔离测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/SessionScopeTest.java)
- [x] **P4-02** 实现版本化批量追加，验证并发旧版本写入被拒绝，必需的写入失败时不会先报告成功。 [并发与提交时序测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/SessionCommitTest.java)
- [x] **P4-03** 记录有外部副作用的工具调用状态，验证下一轮超限或会话提交冲突时不会自动重复执行。 [外部操作与恢复测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/SideEffectRecoveryTest.java)
- [x] **P4-04** 分离[会话记录、工作上下文、运行状态和事件](#上下文会话与隐私)，验证动态资料每次运行加载一次且不重复写入历史。 [动态资料与隔离测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ContextProviderTest.java)
- [x] **P4-05** 每轮按实际模型、可见消息和授权工具计算预算，验证恰好达限可以发送，超限请求零发送。 [预算测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/TokenBudgetTest.java)
- [x] **P4-06** 实现资料裁剪、工具结果精简和增量摘要，验证连续压缩后保留约束与工具配对，摘要失败可退出。 [连续压缩与回放测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/IncrementalSummaryTest.java)
- [x] **P4-07** 接入受限工作空间和长期记忆，验证同一用户可跨会话召回偏好，其他用户和其他租户均无法读写。 [跨会话记忆与同名会话隔离](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/PersonalContextTest.java)

### P5 · 子代理与人工审批

- [x] **P5-01** 用子 Run 统一前台与后台[委派](#工具skill-与子代理)，验证父子关联、权限收窄、资料按需继承和真实终态传递。 [父子运行与独立终态](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ChildRunTest.java)
- [x] **P5-02** 验证后台排队、并发上限、转向、超时和取消，确保结果只交付一次，运行结束后无遗留排队任务。 [后台队列](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/BackgroundQueueTest.java) [单次交付](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/BackgroundDeliveryTest.java)
- [x] **P5-03** 在子任务启动、控制和结果交付时复核授权，验证排队或等待期间撤权后不会启动或泄露结果。 [委派授权与撤权](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/DelegationAuthorizationTest.java)
- [x] **P5-04** 支持等待审批、批准、拒绝和恢复，验证重复批准不会重复执行，批准后仍检查当前权限。 [工具审批](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ToolApprovalTest.java) [审批与委派](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/DelegatedApprovalTest.java)

### P6 · 工作流、文档、检索与存储

- [x] **P6-01** 迁移[类型安全的工作流](#工作流与-rag)，验证条件路由、快照隔离、失败事件和恰好达到步数上限的行为。 [评审分流](../../nonchain-workflow/README.md) · [步数边界](../../nonchain-workflow/src/test/java/io/github/nondirectional/nonchain/workflow/StepLimitTest.java) · [快照](../../nonchain-workflow/src/test/java/io/github/nondirectional/nonchain/workflow/StateSnapshotTest.java)
- [x] **P6-02** 迁移文档解析、OCR、清洗和切分，使用原有样例验证正文顺序、来源与片段位置。 [文档用法](../../nonchain-document/README.md) · [原件检查](../../nonchain-document/src/test/java/io/github/nondirectional/nonchain/document/DocumentSamplesTest.java)
- [x] **P6-03** 串联文档入库与向量化，验证同一版本重复导入不会新增重复片段。 [版本化写入与重试](../../nonchain-rag/README.md)
- [x] **P6-04** 拆分召回、融合、重排序和最终截断，验证初排第 4 名可以经重排进入前 3 名。 [检索与重排](../../nonchain-rag/README.md#召回融合和重排)
- [x] **P6-05** 接入 Elasticsearch，验证向量、BM25、混合检索、过滤、跨知识库隔离以及无命中处理。 [Elasticsearch 读写与检索](../../integrations/nonchain-elasticsearch/README.md)
- [x] **P6-06** 完成带引用的 RAG 问答示例，验证回答能定位到来源文档与片段，无命中时明确返回该状态。 [带来源的问答与无命中处理](../../nonchain-rag/README.md#带来源的问答)
- [x] **P6-07** 合并 JDBC 存储公共逻辑，在真实 MySQL 和 PostgreSQL 上验证建表、会话追加和 Trace 读写。 [JDBC 会话与运行记录](../../integrations/nonchain-jdbc/README.md)

### P7 · 应用验收与发布

- [x] **P7-01** 将 P0 的十个示例变成可运行应用，逐个验证声明的依赖、输出和错误处理。 [十个可运行应用](../../examples/quickstarts/README.md)
- [x] **P7-02** 跑通多用户 Personal Agent 的[最终验收场景](#最终验收场景)，核对会话、工具、子代理、长期记忆和遥测隔离。 [多用户综合验收](../../examples/integration-tests/README.md)
- [x] **P7-03** 清理旧入口与重复实现，检查模块依赖和公开类型，确认厂商 SDK 类型只出现在适配模块。 [检查模块边界](module-boundaries-1.0.md#检查模块边界)
- [x] **P7-04** 更新 README、安装说明、文档索引、示例和迁移指南，列出破坏性变化及旧数据处理方式。 [文档索引](../README.md) · [从 0.x 升级](../migrations/upgrade-1.0.md)
- [x] **P7-05** 在干净环境运行全量构建和集成测试，验证 BOM 与发布制品可用，完成 1.0 发布。 [1.0.0 本地发行与制品验证](release-1.0.md) · [变更日志](../../CHANGELOG.md)

---

## 设计目标与现状

Nonchain 1.0 面向需要在 Java 应用内运行有状态 Agent 的开发者。核心验收场景是多个用户共享一份 Agent 定义，各自拥有独立的身份、会话、资料、记忆和工具权限。只需要模型、文档处理或检索的应用也可以单独引入对应模块。

保留 Maven 单仓库，目标运行环境为 Java 21，使用 record、sealed interface 和模式匹配表达数据与结果，使用虚拟线程承载阻塞式调用，同时限制并发量。Java 11 和 17 的应用需要先升级。1.0 允许删除 0.x 的旧重载和双执行路径，不维护兼容层。旧数据的保留、导出和迁移单独说明。

重构前的代码基线是 `dd163ff`。下表记录 0.x 的问题和 1.0 的对应设计。本文的 Java 片段展示方法体，省略宿主提供的对象和导入。实际运行可从[十个应用](../../examples/quickstarts/README.md)开始。另见[现有架构](architecture.md)和 [Personal Agent 指南](personal-agent.md)。

| 现有实现及影响 | 1.0 的处理 |
| --- | --- |
| `LLM` 有 16 个同步与流式重载，工具定义直接返回 OpenAI SDK 类型 | 收敛为统一的模型请求协议，保留简单调用的快捷方法，协议翻译放到适配器 |
| `Agent` 同时处理模型请求、工具、授权、子代理、记忆和遥测，旧入口与带上下文入口各有执行分支 | 由运行引擎决定下一步，调度、授权、上下文和存储分别负责自己的行为 |
| `Message` 混合模型消息和界面通知，多处重复过滤和修复工具配对 | 保存真实交互，发送前独立组装请求，界面通知经 `onNotice` 单独交付 |
| 普通路径可能先报告完成再写回记忆，部分结果与正常结束都返回 `ChatResult` | 区分模型回答和任务结果，必需的会话提交完成后才能报告成功 |
| 两套 JDBC 实现高度相似，每条消息可能触发整段窗口的读写 | 共享 JDBC 逻辑，采用版本化批量追加，窗口裁剪只影响工作上下文 |

保留并迁移已验证的行为，尤其是运行身份、动态撤权、资料隔离、每轮 Token 预算、并行工具顺序、图快照和失败链路。先使用可控的假模型复现边界，再在新 API 上运行等价测试。分布式调度和通用插件平台暂缓，等待真实应用提出需求。

## P0 的十个目标场景

先写调用方代码，逐个确认哪些对象由应用创建、哪些资源可以共享、失败时应用能拿到什么。下面的场景也是 P7 的示例目录。

| 序号 | 示例 | 应用能观察到的结果 |
| --- | --- | --- |
| 01 | [最小模型调用](../examples/target-api-1.0.md#01-最小模型调用) | 几行代码获得正文，无需创建 Agent |
| 02 | [流式多模态对话](../examples/target-api-1.0.md#02-流式多模态对话) | 发送图片和文字，按顺序得到文本增量与最终用量 |
| 03 | [强类型结构化输出](../examples/target-api-1.0.md#03-强类型结构化输出) | 从文本提取 Java 记录，区分解析失败和校验失败 |
| 04 | [单 Agent 工具循环](../examples/target-api-1.0.md#04-单-agent-工具循环) | 模型调用天气工具后给出答案，应用能查看每一步 |
| 05 | [并行工具与 Skill](../examples/target-api-1.0.md#05-并行工具与-skill) | 一项工具被拒绝，其余调用正常配对，已授权 Skill 生效 |
| 06 | [共享 Agent 的多用户会话](../examples/target-api-1.0.md#06-共享-agent-的多用户会话) | 同名会话互不串线，同一用户能在新会话召回长期偏好 |
| 07 | [大文件读取与上下文压缩](../examples/target-api-1.0.md#07-大文件读取与上下文压缩) | 连续读取大文件后能继续任务，原始交互仍可回放 |
| 08 | [子代理委派与审批](../examples/target-api-1.0.md#08-子代理委派与审批) | 父任务可等待、转向或取消，敏感操作获批后再执行 |
| 09 | [类型安全工作流](../examples/target-api-1.0.md#09-类型安全工作流) | 根据状态选择下一节点，失败后能定位节点与运行 |
| 10 | [文档入库与 RAG 问答](../examples/target-api-1.0.md#10-文档入库与-rag-问答) | 重复导入同一版本只保留一份，答案附来源，空结果可辨认 |

## 模块与依赖方向

模块名统一使用 `nonchain-` 前缀。表中列出仓库内的主要依赖，具体的服务客户端和数据库驱动由适配模块或宿主提供。

| 模块 | 职责 | 主要依赖 |
| --- | --- | --- |
| `bom` | 统一发布版本和依赖管理 | 无运行时依赖 |
| `core` | 运行标识 `RunId` 和取消信号 `CancellationToken` | JDK |
| `model` | 消息、模型请求和响应、流式协议、工具 Schema、Embedding 与模型能力 | `core` |
| `agent` | 执行、工具、授权、会话、上下文、子代理与遥测 | `model`、`core` |
| `workflow` | 类型化状态、节点、路由和快照 | `core` |
| `document` | 解析、OCR、清洗和基础切分 | `core` |
| `rag` | 索引、检索、融合、重排、上下文扩展和引用 | `model` |
| `providers/nonchain-openai` | OpenAI 兼容协议及 DashScope、vLLM 差异 | `model` |
| `integrations/nonchain-jtokkit` | Token 估算 | `model` |
| `integrations/nonchain-jdbc` | 会话、运行记录与 Trace 的持久化 | `agent` |
| `integrations/nonchain-elasticsearch` | 索引及检索后端 | `rag` |
| `testkit` | 假模型、模拟工具、事件与执行断言 | `model` |

应用和 `examples/` 负责组合模块。例如由应用把解析出的片段交给索引流程，模型驱动的语义切分通过组合接入，基础解析器保持独立。工作流节点可以调用 Agent，工作流引擎只依赖 `core`。两个模块各自定义事件，分别使用 `WorkflowEvent` 和 `RunEvent`。

## 模型协议

`ChatModel` 暴露 `capabilities()`、`generate(request)` 和 `stream(request, listener)`。两种调用返回同一类 `ModelResponse`，携带正文、工具调用、停止原因和本次用量。快捷方法复用这套协议。

```java
try (var model = OpenAICompatibleModel.builder()
        .endpoint(endpoint).apiKey(apiKey).model(modelName)
        .capabilities(capabilities).build()) {
    String answer = model.chat("你好");
    var request = ModelRequest.builder()
            .messages(messages).tools(schemas).temperature(0.7).maxOutputTokens(4096).build();
    var response = model.generate(request);

    record Person(String name, int age) {}
    Person person = model.generate("张三今年 28 岁", Person.class);
}
```

宿主按实际部署填写 `capabilities`，以上示例需要结构化输出能力，非空的 `schemas` 还需要工具能力。模型实例共享连接和不可变默认值。能力描述包括上下文窗口、最大输出、流式、多模态、工具和结构化输出。请求参数只作用于本次调用。适配器复用已有 SDK 请求转换和流式工具分片合并逻辑，能力不满足时在发送前返回明确错误。

## Agent 执行模型

| 对象 | 生命周期 | 负责什么 |
| --- | --- | --- |
| `AgentSpec` | 多用户共享 | 名称、指令、模型、可用工具、Skill、委派目标和步数上限 |
| `AgentRuntime` | 应用级 | 公共资源、调度器、授权、会话存储和遥测 |
| `Session` | 跨多次运行 | 会话归属、已提交交互与版本 |
| `Run` | 一次用户请求 | 身份、运行 ID、预算、取消信号、子任务与终态 |
| `Step` | 一轮模型交互 | 模型调用、关联工具动作、结果与用量 |

```java
var assistant = AgentSpec.builder()
    .name("assistant").model(model).instructions("你是一个个人智能助手")
    .tools(calendarTool, fileTool).skills(skills).maxSteps(30).build();

var request = RunRequest.builder()
    .identity(identity).sessionId(sessionId).input("整理今天的工作").build();

try (var runtime = AgentRuntime.builder()
        .sessionStore(store).contextProvider(contextProvider)
        .tokenBudget(budget).authorization(policy).telemetry(telemetry).build()) {
    RunResult result = runtime.run(assistant, request);
}
```

需要异步调度和控制句柄时，使用 `runtime.start(assistant, request, listener)`。调度前绑定进度监听器，返回的 `RunHandle` 提供 `status()`、`steer(...)`、`cancel()` 和 `await()`。同一请求只选一种启动方式。两种入口都由 `RunRequest` 的 `onText` 或 `onThinking` 启用模型流式传输。只订阅进度不会开启流式传输，见[八种组合测试](../../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/AgentOutputChannelsTest.java)。

### 一次 Run 如何推进

1. 创建运行 ID，加载已校验归属的会话和动态资料快照。运行 ID 独立于 Trace 开关。
2. 每轮按当前权限重新发现工具，处理转向消息和收尾指令。后台结果在交付前重新授权。
3. 组装请求，估算输入，按需压缩并重新检查。发送前再检查取消信号。
4. 模型请求工具时，校验并执行本轮动作，记录结果，回到第 2 步。返回文本时，先收集仍需交付的子任务结果，有新资料就继续下一轮。
5. 收尾时提交必需的会话变更，释放本次运行拥有的资源，发布唯一终态。失败时保留可定位的运行 ID 和安全错误信息。

`RunEngine` 推进状态，`StepExecutor` 执行单轮，`RunState` 持有本次进度。运行可处于 `PENDING`、`RUNNING` 或 `WAITING_APPROVAL`。终态分为 `COMPLETED`、`CANCELLED`、`FAILED`、`STEP_LIMIT_REACHED` 和 `BUDGET_EXCEEDED`。允许收尾轮次，但耗尽时即使有部分正文也要保留停止原因。

`RunResult` 包含运行 ID、终态、可用输出、累计用量、步骤结果和失败详情。模型用量未知时保留未知值，避免当成零。父子汇总按实际请求去重。

### 工具、Skill 与子代理

```java
record WeatherInput(String city) {}
record WeatherOutput(String city, double temperature) {}

var weather = Tool.define("weather", "查询城市天气",
    WeatherInput.class, WeatherOutput.class,
    (context, input) -> new WeatherOutput(input.city(), degrees.applyAsDouble(input.city())));
```

- **定义与执行。** 注解和 `Tool.define` 都生成工具描述与处理器绑定。`ToolCatalog` 管理定义，`ToolDispatcher` 选择执行方式，`ToolExecutor` 调用处理器。模型只收到授权后的描述和 Schema。
- **授权。** 身份和资源由宿主显式提供。按本轮发现快照、具体目标、记录归属和当前参数策略求交。默认拒绝，策略异常也拒绝。拦截器、排队或等待可能改变权限，实际操作前重新校验授权和取消状态。
- **结果。** `ToolResult` 用类型区分成功、拒绝、失败和取消。拒绝仅返回固定公开码，跳过后续处理器、重试和结果改写。只在回传模型时转换为文本。
- **Skill。** 使用独立的激活和注入逻辑，沿用同一套授权边界。多工具结果按原调用 ID 配对，完成整组回填后再追加指令。
- **委派。** 每次委派创建子 Run。前台等待，后台排队并可转向，二者复用同一引擎。子权限取父子策略交集，沿用父级身份、取消和隐私边界，按自身模型检查窗口。原始动态资料默认不传，宿主可按目标显式开放。
- **交付与审批。** 获取、转向和隐式收集结果都校验本次运行的具体记录。审批绑定原动作和参数，恢复时复核权限与执行状态。对结果未知的非幂等操作，先核实外部结果，再决定如何继续。

## 上下文、会话与隐私

`Transcript` 保存真实交互，`ModelContext` 是某次模型请求的工作副本，`RunState` 记录执行进度，`RunEvent` 传递进度和终态。界面通知通过 `onNotice` 单独交付。上下文裁剪和摘要不会改写原始交互。

| 来源 | 组装与压缩规则 | 持久化位置 |
| --- | --- | --- |
| 平台指令、Agent 指令 | 保留可信指令及优先级 | 配置 |
| SOUL.md、USER.md、MEMORY.md、检索资料 | 用户可编辑内容只作参考，按相关性裁剪，不提升权限 | 受限工作空间、长期记忆或知识库 |
| 已完成对话与工具交互 | 可精简或摘要，工具调用与结果成组处理 | 会话记录 |
| 当前请求、未完成的工具调用 | 保留原文和完整调用关系 | 当前运行，按会话策略提交交互 |

`ContextAssembler` 每轮组装，预算按实际窗口扣除预留输出，并计入归一化后的可见消息、授权工具 Schema 和协议开销。预算启用时，窗口未知、估算失败或压缩后仍超限都停止发送。子任务结果、Skill、转向和收尾指令也计入下一轮预算。

显式启用 `ContextCompactor` 后，超限时先裁剪低相关资料，再保留长工具结果的首尾片段，仍超限才尝试增量摘要。每次缩减都重新计量。摘要标明覆盖范围和来源角色，按不可信资料处理。必须逐字保留的约束由宿主单独提供。摘要调用也要检查预算，失败时保留上一份有效摘要并停止主请求。详见[压缩策略](../../nonchain-agent/README.md#超限时压缩工作副本)。

`SessionStore.load(key)` 返回带版本的快照，`append(key, expectedVersion, entries)` 批量追加。会话键由宿主校验的租户、用户、Agent 和会话标识构成。写入冲突时只处理未提交的变更。对外部操作单独记录调用状态和幂等标识，避免重新执行整轮。

长期记忆只在同一租户、同一用户、同一 Agent 的不同会话间共享。每条记忆保留来源和版本，更新时单独授权。会话摘要不会自动写入长期记忆。宿主负责认证、资源归属、数据库和检索隔离、凭据、配额与沙箱。

运行事件按消费者区分权限。授权的业务输出通道提供正文，进度订阅者接收允许的事件。Agent 的 Trace 默认关闭，配置 `Telemetry.metadata(store)` 时只记录元数据。录制正文需配置 `Telemetry.recording(store, policy)`、取得本次许可并通过宿主脱敏策略，私密运行不录制正文。受信的 `diagnostics` 回调与 Trace 相互独立，可能收到原始异常，禁止直接转发到公开日志。私密运行不交付该诊断。

## 工作流与 RAG

`Workflow<S>` 使用业务定义的不可变状态，支持自定义快照策略和条件路由。每次运行单独计步，启动下一节点前检查上限，失败时保留节点名与运行 ID。已发出的事件和历史快照不能随后续修改而变化。

文档入库按解析、清洗、切分、批量向量化、写入的顺序执行。保留文档来源、版本和片段位置。查询时先在授权范围内召回，再融合、重排和截断，最后把答案与来源一并交给应用。

```java
var rag = RagPipeline.builder()
    .retriever(retriever).candidateCount(50)
    .reranker(reranker).topK(5).build();

var citedAnswer = rag.answer(model, question);
```

区分各路召回窗口、融合后的候选数和最终返回数。例如先交给重排序器 50 条候选，再选 5 条。记录融合是在客户端还是后端执行，确保实现、示例和部署说明一致。

## 最终验收场景

用可重复的假模型、带调用计数的工具和合成的隐私标记跑通以下场景，再用真实存储验证持久化。

1. 两位用户共享同一个 AgentSpec 和 Runtime，使用同名会话并发请求。各自运行并行工具和排队子代理，互相看不到对方的消息、工具结果、资源或 Trace。
2. 用户 A 保存一项偏好，开启新会话后能召回。旧会话原文保持独立，同租户的用户 B 无法读取或更改这项偏好。在另一租户复用 A 的用户、Agent 和会话标识，验证仍无法读取或更改 A 的偏好。
3. 一次运行连续读入大文件并触发两次压缩。模型仍能依据最初的约束继续工作。模拟摘要失败和窗口超限，确认没有超限请求或重复工具操作。
4. 后台任务排队时撤权，验证子模型未启动。再在等待结果时撤权，验证已完成的内容不会交付。对需要审批的操作重复发送批准，验证工具只执行一次。
5. 模型已回答时模拟会话写入冲突，验证没有提前成功事件。分别在同步、流式和 Trace 开关组合下检查终态、累计用量、运行 ID 和敏感标记的可见范围。
