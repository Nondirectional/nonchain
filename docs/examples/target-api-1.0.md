# Nonchain 1.0 目标 API 示例

这十个 Java 21 片段按[重构路线图](../overview/refactor-1.0.md#p0-的十个目标场景)排列，展示应用怎样发起调用、读取结果和处理失败。**1.0 尚未实现，类型和方法签名都是设计草案。** 需要运行当前版本时，请看 [0.x 示例](overview.md)。P7-01 将把这些片段变成可运行应用。

- 每段都是独立的方法体片段，省略导入和应用初始化。最小依赖按应用直接引入的目标模块列出。若宿主已提供接口实现，示例就可以省略具体的厂商适配器。
- 预期结果使用固定回复、合成数据和可计数的工具，方便重放。真实模型的措辞和用量可能不同。
- 宿主在应用启动时配置可共享的 `ChatModel`、`AgentSpec` 和 `AgentRuntime`，在停机时释放自有资源。每次调用 Agent 都创建独立的 `RunRequest`。身份和资源由宿主认证后传入，模型无法通过消息或工具参数改写它们。
- `host.request(身份, 会话名, 输入)` 是应用对[场景 04](#04-单-agent-工具循环)中请求构造过程的封装。`ui` 代表有权查看本次结果的业务界面。

## 01 最小模型调用

- **最小依赖**　`nonchain-openai`，传递引入 `nonchain-model`。
- **宿主输入**　兼容端点 `endpoint` 和从密钥配置读取的 `apiKey`。

```java
ChatModel model = OpenAICompatibleModel.builder()
    .endpoint(endpoint).apiKey(apiKey).model("qwen-plus").build();

String answer = model.chat("2 加 2 等于几？只返回数字。");
```

- **预期结果**　`answer` 为 `"4"`。一次请求即可拿到正文，无需 Agent 或会话。
- **失败边界**　端点拒绝凭据时，调用报告认证错误。错误消息中不包含密钥。

## 02 流式多模态对话

- **最小依赖**　`nonchain-model`。
- **宿主输入**　支持图像与流式响应的 `ChatModel model`，以及蓝色方块的 PNG 字节数组 `png`。

```java
var request = ModelRequest.builder()
    .messages(List.of(Message.user(
        new TextPart("方块是什么颜色？"), ImagePart.of("image/png", png))))
    .maxOutputTokens(32).build();

var text = new StringBuilder();
ModelResponse response = model.stream(request, delta -> {
    if (delta instanceof ModelDelta.Text part) text.append(part.value());
});
var usage = response.usage();
```

- **预期结果**　按顺序收到“蓝”和“色”，`text.toString()` 与 `response.text()` 都是“蓝色”。最终响应报告本次用量，例如输入 72、输出 2 个 Token。提供方未上报时 `usage` 为 `Optional.empty()`。
- **失败边界**　模型不支持图片时，在发送前报告能力不足，回调次数为零。流中断时，已显示的片段只算部分输出。

## 03 强类型结构化输出

- **最小依赖**　`nonchain-model`。
- **宿主输入**　支持结构化输出的 `ChatModel model`。宿主用 `Person` 声明姓名和年龄。

```java
record Person(String name, int age) {}

try {
    Person person = model.generate("张三今年 28 岁", Person.class);
    ui.show(person.name(), person.age());
} catch (OutputParseException e) {
    ui.show("响应不是合法 JSON");
} catch (OutputValidationException e) {
    ui.show("字段不符合要求", e.path());
}
```

- **预期结果**　由记录类型生成 Schema，响应 `{"name":"张三","age":28}` 映射为 `new Person("张三", 28)`。
- **失败边界**　缺少末尾的 `}` 进入解析分支。把 `28` 换成 `"二十八"` 仍是合法 JSON，进入校验分支，字段路径为 `$.age`。两种情况下都不返回残缺的记录。

## 04 单 Agent 工具循环

- **最小依赖**　`nonchain-agent`。
- **宿主输入**　支持工具的 `model`、已认证的 `identity` 和只允许查天气的 `policy`。工具用固定气温代替外部服务。

```java
record WeatherInput(String city) {}
record WeatherOutput(String city, double temperature) {}

var weather = Tool.define("weather", "查询城市天气",
    WeatherInput.class, WeatherOutput.class,
    (context, input) -> new WeatherOutput(input.city(), 22.0));
var assistant = AgentSpec.builder().name("travel").model(model)
    .tools(weather).maxSteps(3).build();
var runtime = AgentRuntime.builder().authorization(policy).build();

var request = RunRequest.builder().identity(identity)
    .sessionId("trip").input("杭州现在几度？").build();
RunResult result = runtime.run(assistant, request);
ui.show(result.runId(), result.status(), result.output());
result.steps().forEach(step -> ui.show(step.response().text(), step.toolResults()));
```

- **预期结果**　第一步调用 `weather` 一次并收到杭州 22 ℃ 的结果，第二步回答“杭州现在 22 ℃”。`status()` 为 `COMPLETED`，`steps()` 有两项，模型参数只含 `city`。
- **失败边界**　持续请求工具直至耗尽允许的步骤和收尾机会时，终态为 `STEP_LIMIT_REACHED`。界面按终态判断是否完成，即使 `output()` 已有部分正文。

## 05 并行工具与 Skill

- **最小依赖**　`nonchain-agent`。
- **宿主输入**　`model`、`identity`、场景 04 的 `weather`、路况工具 `traffic` 和发信工具 `sendMail`。`policy` 只授权查询天气、路况和激活 `brief`。

```java
var brief = Skill.of("brief", "生成出行简报", () -> "先给建议，再列天气和路况。");
var assistant = AgentSpec.builder().name("travel").model(model)
    .tools(weather, traffic, sendMail).skills(brief).build();
var runtime = AgentRuntime.builder()
    .authorization(policy).maxParallelTools(2).build();

var request = host.request(identity, "trip", "按简报格式给我杭州的出行建议");
var result = runtime.run(assistant, request);
result.steps().forEach(step -> step.toolResults().forEach(action ->
    ui.show(action.callId(), action.result())));
```

- **预期结果**　模型在一轮中给出四个调用 ID，`a` 查天气、`b` 查路况、`c` 发信、`d` 激活简报。即使 `b` 先于 `a` 完成，也按原顺序逐一回填结果。整组结果齐全后才注入简报指令，下一轮先给出行建议。
- **失败边界**　模型可见的工具列表已隐藏 `sendMail`。应用看到调用 `c` 的 `ToolResult.Denied`，模型只收到公开码 `TOOL_NOT_AVAILABLE`。发信次数为零，其他三项各成功一次。若另行拒绝 `brief`，则不读取或注入其正文。

## 06 共享 Agent 的多用户会话

- **最小依赖**　`nonchain-agent`。
- **宿主输入**　同一租户的 `alice` 和 `bob` 共享 `model` 和会话存储 `store`。`preferences` 读取长期偏好，`remember` 经过 `policy` 单独授权后写入偏好。二者按当前身份和 Agent 限定读写范围。两人的事件监听器和界面分别绑定到各自的身份。

```java
var assistant = AgentSpec.builder().name("personal").model(model)
    .tools(remember).build();
var runtime = AgentRuntime.builder().sessionStore(store)
    .contextProvider(preferences).authorization(policy).build();

var a = runtime.start(assistant,
    host.request(alice, "home", "记住我偏好绿茶"), eventsA);
var b = runtime.start(assistant,
    host.request(bob, "home", "记住我偏好咖啡"), eventsB);
if (a.await().status() == RunStatus.COMPLETED) {
    var nextA = runtime.run(assistant, host.request(alice, "new", "我喜欢喝什么？"));
    aliceUi.show(nextA.status(), nextA.output());
}
if (b.await().status() == RunStatus.COMPLETED) {
    var nextB = runtime.run(assistant, host.request(bob, "new", "我喜欢喝什么？"));
    bobUi.show(nextB.status(), nextB.output());
}
```

- **预期结果**　两个 `home` 可以并发运行，各有运行 ID 和会话版本。切换到 `new` 后，A 召回“绿茶”，B 召回“咖啡”，均不加载 `home` 原文。会话键包含租户、用户、Agent 和会话名，长期偏好只使用前三项。
- **失败边界**　另一租户复用 A 的用户 ID、Agent 和会话名，仍无法读写 A 的偏好或访问其 Trace。必需的会话追加发生版本冲突时，成功事件必须等到提交完成，不能为此重放 `remember`。

## 07 大文件读取与上下文压缩

- **最小依赖**　`nonchain-agent`。
- **宿主输入**　`model` 窗口为 8,192 Token。宿主提供估算器 `estimator`、摘要器 `summarizer`、仅可读指定文件的 `readFile` 和 `policy`。`key` 是 `identity` 对应的 `reader/files` 会话键，`store` 保存原始交互。

```java
var reader = AgentSpec.builder().name("reader").model(model)
    .tools(readFile).build();
var runtime = AgentRuntime.builder().sessionStore(store).authorization(policy)
    .tokenBudget(TokenBudget.reserveOutput(1024, estimator))
    .contextCompactor(ContextCompactor.incremental(summarizer)).build();

var request = host.request(identity, "files", "依次读取甲、乙两份报告，只比较工期");
var result = runtime.run(reader, request);
if (result.status() == RunStatus.COMPLETED) {
    var transcript = store.load(key).transcript();
    ui.show(result.output(), transcript.entries().size());
} else {
    ui.show(result.runId(), result.status());
}
```

- **预期结果**　预留 1,024 Token 输出，输入上限为 7,168，含消息、可见工具 Schema 和协议开销。两次读取后分别估算为 8,100 和 8,400，压缩后分别为 4,100 和 7,168，均可发送。压缩只改变 `ModelContext`，回答仍遵循“只比较工期”的约束，`Transcript` 保留两次完整调用及结果。
- **失败边界**　第二次摘要失败且保留旧摘要后仍超限时，以 `BUDGET_EXCEEDED` 结束。超限请求发送零次，两个文件仍各读一次。摘要请求本身也要通过预算检查。

## 08 子代理委派与审批

- **最小依赖**　`nonchain-agent`。
- **宿主输入**　`model`、`identity`、监听器 `events` 和发信工具 `sendMail`。`policy` 允许后台委派给 `writer`，发信权限只授予父任务，且须人工审批。宿主的 `inbox.request` 返回 `CompletionStage<ApprovalDecision>`，将审批绑定到运行 ID、原动作和全部参数。

```java
var writer = AgentSpec.builder().name("writer").model(model)
    .instructions("只起草邮件").build();
var assistant = AgentSpec.builder().name("office").model(model)
    .delegates(writer).tools(sendMail.withSideEffects().requiringApproval()).build();
var runtime = AgentRuntime.builder().authorization(policy)
    .approvalHandler(inbox::request).build();

var request = host.request(identity, "mail", "后台委派 writer 写周报，获批后发给项目组");
RunHandle handle = runtime.start(assistant, request, events);
ui.onSteer(handle::steer);
ui.onCancel(handle::cancel);
RunResult result = handle.await();
ui.show(result.runId(), result.status());
```

- **预期结果**　`writer` 以父子权限的交集起草邮件。等待草稿期间，用户可用 `steer` 向父任务补充要求。发信前 `handle.status()` 为 `WAITING_APPROVAL`，界面仍可操作，`await()` 在工作线程等待。批准原动作并复核权限后发信一次，重复批准也只发一次。
- **失败边界**　子任务排队时撤权则不启动子模型，等待交付时撤权则不交付草稿。拒绝审批、审批期间撤权或在发信前取消均不发信。取消时停止子任务，父任务返回 `CANCELLED`。收件人或正文变化后须重新审批。

## 09 类型安全工作流

- **最小依赖**　`nonchain-workflow`。
- **宿主输入**　待处理的问题数。节点接收并返回不可变的 `Review`，无需模型或 Agent。

```java
record Review(int openIssues, String status) {}

var flow = Workflow.<Review>builder().startAt("check").maxSteps(2)
    .step("check", state -> {
        if (state.openIssues() < 0) throw new IllegalArgumentException("问题数为负");
        return state;
    })
    .route("check", state -> state.openIssues() == 0 ? "ready" : "hold")
    .step("ready", state -> new Review(0, "可发布")).end("ready")
    .step("hold", state -> new Review(state.openIssues(), "待修复")).end("hold")
    .build();

var result = flow.run(new Review(2, "待检查"));
result.failure().ifPresentOrElse(
    error -> ui.show(result.runId(), error.node()),
    () -> ui.show(result.state().status()));
```

- **预期结果**　2 个问题走 `check → hold`，得到“待修复”。0 个问题走 `check → ready`，得到“可发布”。两条路径刚好两步，均正常结束，首个节点的快照仍是“待检查”。参见[可运行示例和快照策略](../../nonchain-workflow/README.md)。
- **失败边界**　输入 `-1` 时可从结果定位运行 ID 和 `check`，后续节点不执行。把上限改为 1 后输入 2，错误指向尚未执行的 `hold`，执行记录只有 `check`。

## 10 文档入库与 RAG 问答

如需从 PDF、DOCX 或图片提取正文，或保留页码和标题层次，参见[文档解析与切分](../../nonchain-document/README.md)。下面使用 UTF-8 的段落序号定位。

[入库示例](../../nonchain-rag/README.md)给出宿主如何绑定范围、设置批次和保留来源位置。同一版本重试直接复用已提交片段，正文、顺序或字段变化时请更新版本。

[检索示例](../../nonchain-rag/README.md#召回融合和重排)展示如何独立配置两路召回窗口。Java 客户端融合后才取重排候选，评分服务只接收问题和候选文本。用 `Reranker.of(scoringModel)` 将响应下标关联回原片段。

见[可运行的问答示例](../../nonchain-rag/README.md#带来源的问答)和[端点测试](../../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/CitedAnswerTest.java)。回答模型须支持 `PRIVATE_CONTEXT`。来源是本次实际提供给模型的完整参考列表。仅需要词项匹配时可调用 `rag.answerQuery(model, SearchQuery.builder().text(question).build())`。

- **最小依赖**　`nonchain-document` 和 `nonchain-rag`。应用把切分后的段落交给索引模块。
- **宿主输入**　UTF-8 文档 `bytes` 的首段是“访客须在前台登记”。宿主将 `store` 限定在本租户的空知识库内，并提供向量模型 `embeddings`、重排器 `reranker` 和回答模型 `model`。

```java
var document = TextParser.utf8().parse(bytes);
List<String> chunks = TextSplitter.paragraphs().split(document.cleanText());
var index = KnowledgeIndex.builder().embeddings(embeddings).store(store).build();
index.upsert("handbook", "v1", chunks);
index.upsert("handbook", "v1", chunks);

var rag = RagPipeline.builder().retriever(index.retriever())
    .candidateCount(10).reranker(reranker).topK(3).build();
var answer = rag.answer(model, "访客在哪里登记？");
ui.show(answer.status(), answer.text());
answer.sources().forEach(source ->
    ui.show(source.documentId(), source.version(), source.chunkIndex()));
```

- **预期结果**　片段按文档、版本和从 0 开始的序号定位。两次导入后片段数仍为 `chunks.size()`。授权范围内最多 10 条候选参与重排，再取前 3 条。回答“在前台登记”，引用指向 `handbook` 的 `v1` 第 0 段。
- **失败边界**　仅在其他知识库有匹配时，`answer.status()` 为 `NO_MATCH`，正文和来源均为空，回答模型调用零次。
