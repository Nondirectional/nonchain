# 共享 Agent 与独立运行

Java 21 应用导入 [BOM](../nonchain-bom/pom.xml) 并声明 `io.github.nondirectional:nonchain-agent`。业务代码通过 `AgentSpec` 共享模型、可信指令和执行配置，通过 `AgentRuntime` 发起调用。宿主负责认证，并提供可以并发调用的模型。

## 离线运行一次

下面是一个 Java 方法体。测试中额外以 `test` 范围引入 `nonchain-testkit`，使用 `io.github.nondirectional.nonchain.agent`、`io.github.nondirectional.nonchain.model` 和 `io.github.nondirectional.nonchain.testkit` 包。

```java
var model = ScriptedChatModel.of(
        ModelResponse.text("杭州").withUsage(new TokenUsage(8, 1)));
var assistant = AgentSpec.builder().name("travel").model(model)
        .instructions("只返回城市名。").maxSteps(3).build();
var runtime = AgentRuntime.builder().build();

var request = RunRequest.builder()
        .identity(new RunIdentity("demo", "alice"))
        .sessionId("home").input("西湖在哪座城市？").build();
var result = runtime.run(assistant, request);
if (result.status() == RunStatus.COMPLETED) {
    System.out.println(result.output());
} else {
    System.out.println(result.runId() + " " + result.status());
}
model.assertExhausted();
```

此例输出 `杭州`，`result.steps()` 中有一个步骤，`result.usage()` 包含输入 8、输出 1 个 Token。脚本模型只负责重放合成数据，真实服务接入见[兼容端点](../providers/nonchain-openai/README.md)。

## 流式正文与进度

`onText` 启用模型流式调用，要求模型支持 `STREAMING`。单独设置 `onEvent` 可以在同步调用中观察进度。下面的方法体与前例独立运行。

```java
var model = ScriptedChatModel.of(ModelResponse.text("出发"));
var assistant = AgentSpec.builder().name("travel").model(model).build();
var text = new StringBuilder();
var events = new java.util.ArrayList<RunEvent>();
var request = RunRequest.builder()
        .identity(new RunIdentity("demo", "alice"))
        .sessionId("trip").input("可以出发了吗？")
        .modelCallBudget(1).onText(text::append).onEvent(events::add).build();
var result = AgentRuntime.builder().build().run(assistant, request);
System.out.println(text + " " + result.status());
model.assertExhausted();
```

此例输出 `出发 COMPLETED`。事件依次为运行开始、步骤开始、模型开始、模型完成、步骤完成和唯一终态，均使用 `result.runId()`。两个回调在执行线程上按顺序交付，宜尽快返回。正文、进度和诊断监听器抛出的非致命异常或断言错误不会改变结果、触发重试或阻断其他订阅。JVM 资源故障和线程强制终止不在此保证内。

正文通道会收到各轮的文本增量，排除思考内容、工具参数和结束标记。以最终模型响应确定每一步的结果。成功时 `output()` 为最终答案。中断时可读取当轮已收到的正文，若没有则保留最近一轮可用内容。一次调用只发送了部分正文时，不会增加已完成步骤。

## 启动、观察与控制

`start` 默认在 Java 21 虚拟线程上运行，先绑定进度监听器，再启动模型循环。下面的方法体与前两例独立运行，模型只返回一次。

```java
var model = ScriptedChatModel.of(ModelResponse.text("已安排"));
var assistant = AgentSpec.builder().name("travel").model(model).build();
var request = RunRequest.builder().identity(new RunIdentity("demo", "alice"))
        .sessionId("trip").input("安排明天的行程").build();
var runtime = AgentRuntime.builder().build();
var events = new java.util.ArrayList<RunEvent>();
RunHandle handle = runtime.start(assistant, request, events::add);
RunResult result = handle.await();
var replay = new java.util.ArrayList<RunEvent>();
var subscription = handle.subscribe(replay::add);
subscription.close();
System.out.println(result.output() + " " + handle.status());
model.assertExhausted();
```

输出为 `已安排 COMPLETED`。即使运行很快结束，`events` 和 `replay` 也都从 `Started` 开始，以同一个 `Terminal` 结束。每个句柄仅控制一个运行，宿主应当限制谁能获得它。

- `runId()` 和 `status()` 可随时读取。多个调用方可以等待同一个结果。普通回调在运行线程上调用 `await()` 会遇到自等待，框架在终态前抛出 `IllegalStateException`。终态回调可以直接读取结果。
- `subscribe(listener)` 按发布顺序补发从启动至今的进度，然后继续接收新事件。补发可在订阅线程上执行，期间发生的新事件会依次跟进。每个订阅的回调串行执行，`close()` 会停止后续交付，已开始的回调可以结束。多个订阅共用可变数据时由宿主同步访问。
- `steer("改为下午出发")` 返回 `true` 表示已接收。运行会将消息作为用户输入，按先后顺序放在完整工具结果组之后。模型已在回答时，新增内容会触发下一轮。取消、调用配额、步数上限和失败仍能阻止该轮发送。
- `cancel()` 首次受理时返回 `true`。它和请求上的外部取消信号都能阻止启动下一步。正在执行的调用需要主动检查信号，忽略信号的宿主代码可能让 `await()` 继续等待。取消已受理或运行已进入结束阶段时，取消和转向都返回 `false`。

模型或工具返回时，运行时会先检查取消信号，再交付录制策略和完成事件。信号随后复位也不会重新开放运行。如果模型、工具或运行线程读取宿主信号时遇到一般运行时异常，框架会记住这次故障，保留已完成的响应、用量与工具结果，并通过 `context.cancellation()` 通知其他在途工具协作停止。因信号异常停止或尚未执行的同组动作按调用 ID 回填 `ToolResult.Failed`，整次运行以 `FAILED` 结束。宿主应检查逐项结果，避免重复执行已成功的外部操作。

更多边界见[句柄与竞态测试](src/test/java/io/github/nondirectional/nonchain/agent/RunHandleTest.java)。

## 观察进度与记录 Trace

业务结果、运行进度和遥测需要分别授权。下面的通道只交给对应的消费者。

| 入口 | 可见信息 |
| --- | --- |
| `onText`、`onThinking` | 各自启用流式调用，只交付正文或思考增量。思考增量仅交给显式绑定的可信接收者 |
| `notice(kind, text)`、`onNotice` | 宿主添加并单独订阅的界面通知。类型可为空，未绑定接收者时丢弃。通知不进入模型、事件回放或 Trace |
| `onEvent`、`RunHandle.subscribe` | 运行、步骤、模型和工具的进度。工具按步骤号和原始顺序中的位置关联，序号从 1 开始。开始处理请求不代表已经执行外部操作。模型异常见 `ModelFailed`，工具结果类别见 `ToolFinished.outcome()` |
| `RunResult` | 授权业务方可读取最终正文和各步原始模型响应，包括模型提供的思考内容、工具调用和结构化结果。不要把整个结果转发给进度订阅者 |
| `Telemetry` | 默认关闭。开启元数据记录后保存运行状态、步骤数、窗口、用量、耗时和父子关联 |

下面是一个独立方法体。存储只保留最近访问的 100 次运行。宿主先校验归属，再用完整会话键和运行 ID 读取记录。

```java
var traces = new InMemoryTraceStore(100);
var runtime = AgentRuntime.builder().telemetry(Telemetry.metadata(traces)).build();
var model = ScriptedChatModel.of(ModelResponse.text("已安排"));
var assistant = AgentSpec.builder().name("travel").model(model).build();
var request = RunRequest.builder().identity(new RunIdentity("demo", "alice"))
        .sessionId("trip").input("安排明天的行程").build();
var result = runtime.run(assistant, request);
var trace = traces.find(SessionKey.of(assistant, request), result.runId()).orElseThrow();
var restored = TraceCodec.decode(TraceCodec.encode(trace));
System.out.println(restored.status() + " " + restored.spans().size());
model.assertExhausted();
```

此例输出 `COMPLETED 2`，包含一个运行和一个模型调用。Trace 在终态交付前按整次运行保存。JSON 不包含会话键。调用方应从可信存储按归属读取，不能把外部 JSON 或运行 ID 当成访问凭证。属性中的整数使用 `Long`，小数使用有限的 `Double`。属性最多嵌套 32 层。读写时键名最长 50,000，字符串值最长 20,000,000，均按 Java 的 `String.length()` 计算。

记录内容要同时配置 `Telemetry.recording(store, policy)` 和请求的 `allowContentRecording(true)`。宿主策略按会话与字段接收原文，返回允许保存的脱敏值，返回 `null` 跳过该字段。私密请求始终只记录元数据。策略抛出非致命异常或返回超长值时，丢弃整次运行已收集的正文，保留元数据。存储失败不改变业务结果。受信策略必须支持并发，不得在策略内转发或记录原文。

例如，只记录已去除敏感内容的回答时，策略可对 `TracePolicy.Field.ANSWER` 返回业务脱敏结果，对其他字段返回 `null`。录制策略按原始消息角色区分指令和用户输入。适配器合并角色或添加内容后，只使用实际消息条数做统计。工具参数和结果只有成功动作才可能交给策略，后续请求不会把工具结果重新当作用户文本交付。

模型的思考字段、图片字节、原始异常和界面通知始终不进入 Trace。层级和隐私边界见[追踪测试](src/test/java/io/github/nondirectional/nonchain/agent/RunTraceTest.java)和[隐私测试](src/test/java/io/github/nondirectional/nonchain/agent/RunPrivacyTest.java)。

## 关闭运行时与复用资源

`run` 在调用线程上执行。`start` 默认每次创建一个虚拟线程，结束后线程退出。`maxConcurrentAsyncRuns` 默认是 128，限制单个运行时中执行和排队的异步任务总数。达到上限时，`start` 立即抛出 `RejectedExecutionException`，不调用模型、不发送进度。同步调用的并发量由宿主控制。

应用可以把执行器借给运行时。下面的代码用同一线程池先后运行两个任务，并在关闭运行时后继续向线程池提交工作。示例方法声明 `throws Exception`，以便等待线程池返回结果。

```java
var model = ScriptedChatModel.of(ModelResponse.text("第一项"), ModelResponse.text("已完成"));
var assistant = AgentSpec.builder().name("travel").model(model).build();
var requests = RunRequest.builder().identity(new RunIdentity("demo", "alice")).sessionId("trip");
try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
    RunResult last;
    try (var runtime = AgentRuntime.builder().executor(pool).maxConcurrentAsyncRuns(2).build()) {
        runtime.start(assistant, requests.input("安排行程").build(), ignored -> {}).await();
        last = runtime.start(assistant, requests.input("确认行程").build(), ignored -> {}).await();
    }
    int calls = pool.submit(model::callCount).get();
    System.out.println(last.output() + " " + calls);
}
model.assertExhausted();
```

此例输出 `已完成 2`。`AgentRuntime.close()` 可以重复调用。关闭后新调用会抛出 `IllegalStateException`，已获准的运行继续执行。关闭操作不等待，也不打断线程。宿主应先停止接收请求，关闭运行时，等正在进行的 `start` 返回并收齐句柄，再等待所有同步调用和句柄结束，最后释放自己拥有的模型、客户端、执行器和存储。借入 SDK 客户端时同样由宿主负责关闭，见[适配器说明](../providers/nonchain-openai/README.md)。

借入的执行器必须让每个已接收的任务执行一次，或在提交时明确抛出拒绝异常。静默丢弃任务、强制清空队列可能使句柄一直等待。取消已排队的运行后，任务在获得执行机会时返回 `CANCELLED`，不会调用模型。运行在终态通知前归还名额。使用有限大小的线程池时，请避免在工作线程内等待排在同一线程池队列中的任务。详见[资源所有权测试](src/test/java/io/github/nondirectional/nonchain/agent/ResourceOwnershipTest.java)。

## 声明工具

用一个输入记录描述模型可填写的业务字段。`Tool.define` 和带 `@ToolDef` 的方法使用相同的[参数绑定规则](../nonchain-model/README.md#工具参数)。下面两种声明均生成仅含 `city` 的参数 Schema。

```java
record WeatherInput(String city) {}
record WeatherOutput(String city, double temperature) {}

var weather = Tool.define("weather", "查询城市天气", WeatherInput.class, WeatherOutput.class,
        (context, input) -> new WeatherOutput(input.city(), 18));

class WeatherService {
    @ToolDef(name = "weather", description = "查询城市天气")
    public WeatherOutput query(WeatherInput input, ToolContext context) {
        return new WeatherOutput(input.city(), 18);
    }
}
var catalog = ToolCatalog.scan(new WeatherService());
var schema = catalog.schemas().getFirst();
System.out.println(schema.name() + " " + schema.equals(weather.schema()));
```

输出为 `weather true`。可在定义上使用 `.tools(weather)` 或 `.tools(catalog)`。每次设置都替换整个目录。`ToolCatalog.of` 保留注册顺序，`scan` 只扫描给定对象所属类直接声明的公开实例方法，按工具名排序。重名会拒绝注册。

注解方法接受一个输入记录，另可在其前或后声明 `ToolContext`。运行时从宿主的运行信息提供上下文，模型参数不能注入身份。返回类型可以是记录、字符串、布尔值、受支持的数值或枚举，不能返回空值。使用命名模块时，需要让 Agent 能访问注解方法、模型库能访问记录的构造器和访问器。共享的处理器及其宿主对象应支持并发调用。

`AgentSpec.tools().schemas()` 供宿主查看全部注册信息。注册本身不授予权限。参见[Schema 和宿主注入测试](src/test/java/io/github/nondirectional/nonchain/agent/ToolSchemaTest.java)。

## 让宿主决定哪些工具可以执行

`authorization` 默认为拒绝。下面的脚本只允许查询杭州，模型能看到的 `city` 候选只有杭州。第二步核对工具结果之后才回答。

```java
record WeatherInput(String city) {}
record WeatherOutput(String city, double temperature) {}

var readings = ResourceKey.of("temperature", Double.class);
var weather = Tool.define("weather", "查询天气", WeatherInput.class, WeatherOutput.class,
        (context, input) -> new WeatherOutput(input.city(), context.require(readings)))
        .targets("city", "杭州", "上海");
var model = ScriptedChatModel.builder().reply(ModelResponse.tools(java.util.List.of(
        new ToolCall("a", "weather", "{\"city\":\"杭州\"}")))).respond(call -> {
    var result = call.request().messages().getLast();
    if (!result.equals(Message.toolResult("a", "{\"city\":\"杭州\",\"temperature\":22.0}"))) {
        throw new IllegalStateException("未取得授权的天气结果");
    }
    return ModelResponse.text("杭州现在 22 ℃");
}).build();
var assistant = AgentSpec.builder().name("travel").model(model).tools(weather).build();
var request = RunRequest.builder().identity(new RunIdentity("demo", "alice"))
        .resource(readings, 22.0).sessionId("trip").input("杭州现在几度？").build();
try (var runtime = AgentRuntime.builder().authorization(access ->
        access.context().identity().equals(new RunIdentity("demo", "alice"))
                && access.toolName().equals("weather")
                && access.target().filter("杭州"::equals).isPresent()).build()) {
    System.out.println(runtime.run(assistant, request).output());
}
model.assertExhausted();
```

输出为 `杭州现在 22 ℃`。`ResourceKey` 按对象身份匹配。同名、同类型的新键无法取回资源。`get(key)` 返回可选值，`require(key)` 在缺失时抛出异常。请求只冻结绑定，实际句柄仍归宿主管理。宿主负责校验资源归属，工具作者负责限制返回的业务数据。不要把凭据写进工具描述、结果或日志。

- `ToolAccess.discovery()` 为真时尚无调用 ID 或参数。声明 `targets` 后逐个询问具体候选，由本轮获准候选生成 `enum`。对应的注解写法为 `@ToolDef(name = "weather", description = "查询天气", targetField = "city", targets = {"杭州", "上海"})`。目标字段必须是必填字符串。没有目标的工具按名称询问。
- 执行时先核对本轮快照和目标，再用 `arguments()` 检查业务参数。未声明的 `tenantId`、`userId`、`agentId`、`sessionId` 会被忽略。同名的已声明字段按普通业务参数处理。只信任 `context().identity()` 和 `context().session()`。构造器改变目标会被拒绝，其他归一化后的值也须通过策略。构造器、访问器和相等性方法应当纯粹、稳定。
- 策略须支持并发和重复检查，及时反映权限变化。可信的 `onToolAttempt` 回调收到获准的实际参数，返回后再次校验。若此时撤权，仅发 `ToolDenied`，没有执行起止事件。发布 `ToolStarted` 并完成本次同步交付后还会复核。通过 `RunHandle.subscribe` 订阅时，如果其他线程仍在回放进度，订阅者可能晚于实际调用收到开始事件。需要在执行前作决定时请用授权策略或 `onToolAttempt`。对必须与授权原子完成的外部写入，宿主应在目标服务内再次校验。
- 未发现的名称返回 `TOOL_NOT_AVAILABLE`，未获准的目标返回 `TOOL_TARGET_NOT_ALLOWED`，执行时拒绝或策略异常分别返回 `TOOL_DENIED` 和 `TOOL_AUTH_ERROR`。发现阶段的策略异常会隐藏相应候选。拒绝事件只含运行 ID、步骤、位置和公开码。策略诊断不进入模型、事件或 Trace。

参见[资源隔离](src/test/java/io/github/nondirectional/nonchain/agent/HostResourcesTest.java)、[授权与撤权](src/test/java/io/github/nondirectional/nonchain/agent/ToolAuthorizationTest.java)和[诊断隐私](src/test/java/io/github/nondirectional/nonchain/agent/ToolPrivacyTest.java)。

## 拦截工具调用

下面的前置拦截器只放行公开指南。后置拦截器把内部编号替换成公开提示。被拒绝的第二个调用会跳过后置处理。

```java
record Read(String path) {}
var read = Tool.define("read", "读取文档", Read.class, String.class,
        (context, input) -> "已读取，内部编号 123");
var model = ScriptedChatModel.of(ModelResponse.tools(java.util.List.of(
        new ToolCall("a", "read", "{\"path\":\"public/guide\"}"),
        new ToolCall("b", "read", "{\"path\":\"internal/guide\"}"))),
        ModelResponse.text("已读取公开文档"));
var assistant = AgentSpec.builder().name("guide").model(model).tools(read).build();
var request = RunRequest.builder().identity(new RunIdentity("demo", "alice"))
        .sessionId("docs").input("读取指南").build();
try (var runtime = AgentRuntime.builder()
        .authorization(access -> access.toolName().equals("read"))
        .beforeToolCall(access -> "public/guide".equals(access.arguments().get("path")))
        .afterToolCall((access, result) -> result instanceof ToolResult.Success
                ? new ToolResult.Success("已读取") : new ToolResult.Failed("请稍后重试"))
        .build()) {
    var actions = runtime.run(assistant, request).steps().getFirst().toolResults();
    System.out.println(((ToolResult.Success) actions.getFirst().result()).content());
    System.out.println(((ToolResult.Denied) actions.getLast().result()).code());
}
model.assertExhausted();
```

输出依次为 `已读取` 和 `TOOL_DENIED`。拦截器由宿主注册，按各自的注册顺序执行。运行时在构建时复制列表，共享的回调须支持并发。

1. 通过本轮发现、目标检查、授权、参数绑定和 `onToolAttempt` 后，前置拦截器依次取得绑定后的只读参数。返回 `false` 时直接拒绝，不调用剩余拦截器或处理器。每次放行后都要重新校验取消和权限。
2. 普通工具的处理器正常返回或抛出普通异常时，后置拦截器依次收到上一步的 `ToolResult.Executed`。其中只有 `Success` 与 `Failed`。可以脱敏、提供替代结果或用 `new ToolResult.Failed("公开提示")` 保留失败状态。框架默认只给出 `TOOL_FAILED`。请确保替代文字可以交给模型。
3. 拦截器抛出普通异常或返回空结果时，调用以固定的失败结果结束。准备回调或拦截器遇到已取消的独立任务时，只有运行本身也收到取消信号才会取消整次运行。取消或撤权会阻止继续处理和交付中间内容。已经产生的外部副作用不会回滚，框架不会自动重试该调用。
4. 事件和 Trace 以最终结果类型为准。成功的业务文本即使碰巧是 `TOOL_DENIED`，仍然按成功处理。授权拒绝只能带公开码，不能被当作普通执行错误改写。

参见[工具参数测试](src/test/java/io/github/nondirectional/nonchain/agent/ToolArgumentsTest.java)、[拦截链测试](src/test/java/io/github/nondirectional/nonchain/agent/ToolInterceptorsTest.java)和[结果类型测试](src/test/java/io/github/nondirectional/nonchain/agent/ToolResultTest.java)。

## 同一轮并行调用工具

`maxParallelTools` 默认是 1，工具在推进本次运行的线程中按顺序执行。多项查询彼此独立时，可以设置每轮的并发上限。一个调用结束就可以开始下一项。无论完成顺序如何，`Step` 和下一次模型请求都按原调用 ID 一一配对。

```java
record City(String name) {}
var weather = Tool.define("weather", "查询天气", City.class, String.class,
    (context, city) -> city.name() + "晴");
var model = ScriptedChatModel.of(ModelResponse.tools(List.of(
    new ToolCall("a", "weather", "{\"name\":\"杭州\"}"),
    new ToolCall("b", "weather", "{\"name\":\"宁波\"}"))), ModelResponse.text("两地晴"));
var bot = AgentSpec.builder().name("travel").model(model).tools(weather).build();
var input = RunRequest.builder().identity(new RunIdentity("org", "alice"))
    .sessionId("trip").input("杭州和宁波天气如何").build();
try (var app = AgentRuntime.builder().authorization(a -> a.toolName().equals("weather"))
        .maxParallelTools(2).build()) {
    var result = app.run(bot, input);
    System.out.println(result.steps().getFirst().toolResults().stream().map(ToolAction::callId).toList());
}
```

输出为 `[a, b]`。上限按每次运行的一组调用计算。多项并行时，每项使用独立的虚拟线程，不占用宿主提供的运行线程池，也不继承调用方的线程变量。准备、授权、拦截、处理器和录制策略都可能并发执行。请使用本次调用的 `ToolContext`，让共享资源支持并发访问。相互依赖的操作应串行执行。

- 每项开始时重新检查取消和权限。单项拒绝或普通失败不会取消其余调用。取消后停止发起新的业务操作，等待已开始的处理器协作退出，再交付完整步骤和终态。处理器应检查 `context.cancellation()`，不能等待当前运行的句柄。
- 工具进度按原位置关联。不同位置的事件可以交错。一个订阅仍按发布顺序逐条消费，补发或排队的事件不借用当前工具的追踪标识。需要在执行前做决定时，请使用授权策略或前置拦截器。

参见[并行调用测试](src/test/java/io/github/nondirectional/nonchain/agent/ParallelToolsTest.java)。

## 记录外部操作

会改动外部状态的处理器用 `withSideEffects()` 或 `@ToolDef(sideEffects = true, ...)` 标记。授权规则不变。这个例子用内存集合模拟外部服务按幂等标识接收一次预订。调用配额只够请求第一轮，工具仍然完成，模型无法继续回答。

```java
record Reserve() {}
var accepted = java.util.concurrent.ConcurrentHashMap.<String>newKeySet();
var reserve = Tool.define("reserve", "预订", Reserve.class, String.class, (host, input) -> {
    String key = host.idempotencyKey().orElseThrow();
    return accepted.add(key) ? "已受理" : "已收到过这次预订";
}).withSideEffects();
var model = ScriptedChatModel.of(ModelResponse.tools(List.of(new ToolCall("a", "reserve", "{}"))));
var spec = AgentSpec.builder().name("desk").model(model).tools(reserve).build();
var request = RunRequest.builder().identity(new RunIdentity("team", "alice"))
    .sessionId("home").input("预订").modelCallBudget(1).build();
try (var runtime = AgentRuntime.builder().authorization(a -> a.toolName().equals("reserve"))
        .toolEffectRecorder((owner, effect) -> System.out.println(effect.status())).build()) {
    var result = runtime.run(spec, request);
    System.out.println(result.status() + " " + accepted.size() + " " + result.effects().size());
}
```

输出依次为 `PENDING`、`RETURNED` 和 `BUDGET_EXCEEDED 1 1`。框架为每次操作生成独立的随机幂等标识，在同一操作的各条记录中沿用。运行 ID、步骤和原始位置用于核对顺序和拒绝重复执行，不能由这些公开信息还原幂等标识。新运行或下一步会得到新标识，即使模型复用了调用 ID。相同业务意图的多次请求仍须由应用核对。幂等标识不能用于授权。

- 工具获准后，先记录 `PENDING`，再检查权限与取消。此时被拒绝或取消会记为 `NOT_STARTED`。若第一次记录就抛错，处理器不会执行，运行结果保留本地的 `NOT_STARTED`。
- 处理器正常返回即记为 `RETURNED`。业务是否成功以外部系统为准。记录回调返回后先复核权限与取消，格式化后在交付结果前再次核对。撤权后保留操作状态，只回填拒绝。返回值校验、格式化、后置拦截和会话提交不会改写这条事实。
- 处理器抛错时记录 `UNKNOWN`，停止同组后续操作，通知进行中的同伴退出，运行按 `TOOL_OUTCOME_UNKNOWN` 报错。宿主记录失败时按 `EFFECT_RECORD_ERROR` 报错。工具读取 `context.cancellation()` 时，真实的宿主取消一经读到即对本次运行生效。同伴故障引起的停止信号只用于协作退出。尚在执行的处理器或记录回调仍能触发真实的宿主取消，即使记录回调随即抛错，运行也以取消结束，并保留各项操作的实际状态。不要通过拦截器伪造未知操作的成功回执。
- 不配置接收方时，`RunResult.effects()` 仍按步骤和位置列出状态。需要跨进程核查时，宿主应提供支持并发的持久化 `toolEffectRecorder`，按完整会话归属及幂等标识保存每次更新，保存完成后再返回。外部服务也要支持幂等标识。只有 `PENDING` 或结果未知时，先核对外部状态。会话提交冲突和下一轮超限都不会自动重放处理器。

记录只交给获准宿主。参数、调用者提供的内容和异常原文不写入操作记录，工具名称取自受信注册信息。框架不会把幂等标识写入模型请求、事件或 Trace。处理器应避免在返回值中暴露标识。参见[声明测试](src/test/java/io/github/nondirectional/nonchain/agent/SideEffectDefinitionTest.java)、[记录与撤权测试](src/test/java/io/github/nondirectional/nonchain/agent/SideEffectRecordingTest.java)和[并行恢复测试](src/test/java/io/github/nondirectional/nonchain/agent/SideEffectRecoveryTest.java)。

## 让人批准敏感操作

用 `requiringApproval()` 或 `@ToolDef(approvalRequired = true, ...)` 标记每次都需要审批的工具。会发信等外部写入的工具还要单独标记副作用。下面只模拟一次审批和发信，示例线程代替已经验证身份的审批人完成决定。

```java
record Mail(String to, String body) {}
var submitted = new java.util.concurrent.CompletableFuture<ApprovalRequest>();
var answer = new java.util.concurrent.CompletableFuture<ApprovalDecision>();
var mail = Tool.define("send", "发信", Mail.class, String.class,
    (host, input) -> "已受理").withSideEffects().requiringApproval();
var model = ScriptedChatModel.of(ModelResponse.tools(List.of(
    new ToolCall("one", "send", "{\"to\":\"team\",\"body\":\"周报\"}"))),
    ModelResponse.text("已处理"));
var spec = AgentSpec.builder().name("office").model(model).tools(mail).build();
var request = RunRequest.builder().identity(new RunIdentity("team", "alice"))
    .sessionId("mail").input("发送周报").build();
try (var runtime = AgentRuntime.builder()
        .authorization(a -> a.toolName().equals("send") && a.context().origin().isEmpty()
            && (a.discovery() || "team".equals(a.arguments().get("to"))))
        .approvalHandler(item -> {
            submitted.complete(item);
            return answer;
        }).build()) {
    var handle = runtime.start(spec, request, ignored -> {});
    var item = submitted.join();
    System.out.println(handle.status());
    boolean confirmed = item.runId().equals(handle.runId())
        && item.arguments().equals(Map.of("to", "team", "body", "周报"));
    answer.complete(confirmed ? item.approve() : item.reject());
    System.out.println(handle.await().status());
}
```

输出依次为 `WAITING_APPROVAL`、`COMPLETED`。生产系统为每次请求创建独立的审批记录和异步结果。核对 `session()`、`origin()`、步骤、位置、工具、目标、原始业务参数 `rawArguments()` 和实际参数 `arguments()`。审批工具的实际参数用 `Float`、`Double` 保留浮点正负零，授权策略应同时处理原始十进制数和实际浮点数。按不可信输入展示参数与模型调用 ID。仅使用本请求生成的决定。即使内容一样，另一次调用仍须单独批准。

- 宿主负责审批人身份、有效期和工单清理。`approvalHandler` 可并发调用，应立即返回异步结果。在运行占用唯一执行线程时，审批决定须由其他线程提交。`run` 会同步等待，交互应用可用默认异步 `start`，在工作线程调用 `await`。
- 所有待决项退出前，外层句柄保持等待状态，包括子运行发起的审批。转向在下一轮处理。取消不要求审批渠道先回复。单项人工拒绝不影响同伴。已确认失去必要的委派或草稿权限时，同一运行中的其他审批也退出。`close()` 停止新的运行准入，宿主仍须处理已接收的运行。本接口仅用于进程内尚未结束的运行。
- 人工拒绝返回 `TOOL_DENIED`。没有审批渠道、渠道失败、返回空值或决定不匹配时，返回 `TOOL_AUTH_ERROR`。审批本身不授予权限。批准后会复核工具与委派权限、绑定值和停止状态。保持输入稳定，在外部服务再次校验权限和幂等性。未开始就被拒绝的操作不会发信。已登记意图时可用 `NOT_STARTED` 确认处理器未执行。
- 审批渠道私有信息不进入事件、会话、模型或 Trace。原工具调用和业务输出仍按既有规则处理。参见[单次审批](src/test/java/io/github/nondirectional/nonchain/agent/ToolApprovalTest.java)、[并行等待](src/test/java/io/github/nondirectional/nonchain/agent/ApprovalConcurrencyTest.java)及[后台起草与发信](src/test/java/io/github/nondirectional/nonchain/agent/DelegatedApprovalTest.java)。

## 按需加载 Skill

Skill 由宿主提供可信指令。注册时指定名称、模型可见的说明和正文来源。下面的例子中，第一轮请求只带说明和无参数 Schema，模型选择简报后才读取一次正文。

```java
var brief = Skill.of("brief", "生成出行简报", () -> "先给建议，再列天气和路况。");
var model = ScriptedChatModel.of(
    ModelResponse.tools(List.of(new ToolCall("d", "brief", "{}"))),
    ModelResponse.text("建议乘地铁。天气晴，路面拥堵。"));
var assistant = AgentSpec.builder().name("travel").model(model).skills(brief).build();
var input = RunRequest.builder().identity(new RunIdentity("org", "alice"))
    .sessionId("trip").input("给我一份出行简报").build();
try (var app = AgentRuntime.builder().authorization(a -> a.toolName().equals("brief")
        && a.context().identity().userId().equals("alice")).build()) {
    var result = app.run(assistant, input);
    System.out.println(result.output());
    model.assertExhausted();
}
```

输出为 `建议乘地铁。天气晴，路面拥堵。`。固定正文可以直接传字符串。`skills(...)` 替换整个目录，也可以传入 `SkillCatalog.of(...)`。目录保留顺序，拒绝重复名称、普通工具名、委派目标名和三个保留名 `delegate_to_subagent`、`get_subagent_result`、`steer_subagent`。共享的内容供应者必须支持并发读取，正文应来自可信来源。

- 每轮先决定可见性。执行时检查空参数、当前发现权限和本次调用权限。未发现或加载前已被拒绝的调用只返回相应公开码，正文读取次数为零。若在加载期间撤权，读取可能已经发生。框架会在供应者返回时复核权限与取消状态，丢弃不再获准的正文。空正文或普通加载异常得到 `ToolResult.Failed`。Skill 跳过普通工具的准备回调和前后置拦截器。
- 每个成功调用都在原 ID 上确认已加载，正文不进入回执。并行调用全部结束后，框架按原位置发布 `SkillActivated`，事件只含运行 ID、步骤号和位置。同一订阅按发布顺序串行交付，回调线程可以变化。
- 指令只加入当前运行的模型请求，位于整组工具结果之后、后续转向或收尾指令之前。默认用系统角色，配置和模型声明都须支持多条系统消息。任一处不支持时用带 `[Framework System Instruction]` 边界的用户消息。显式调用 `brief.asUserMessage()` 则使用 `[Skill: brief]` 边界。
- 后续每轮在组装和发送前继续核对发现权限和原调用权限，失去权限的指令会被移除。模型准备和发送前，运行时都会在 Skill 权限检查之间读取两处模型能力声明，任一检查发现撤权都会阻止交付失效的副本。宿主若需要让撤权与在途调用原子互斥，还须在模型服务端控制访问。自动注入的正文不会作为用户或系统消息交给录制策略。模型仍可能在生成的回答中引用它，宿主应为回答选择适当的展示和录制策略。

参见[定义校验](src/test/java/io/github/nondirectional/nonchain/agent/SkillDefinitionTest.java)、[发现与命名](src/test/java/io/github/nondirectional/nonchain/agent/SkillDiscoveryTest.java)、[混合调用与指令顺序](src/test/java/io/github/nondirectional/nonchain/agent/SkillActivationTest.java)和[撤权与隐私](src/test/java/io/github/nondirectional/nonchain/agent/SkillAuthorizationTest.java)。

## 按会话加载和提交历史

宿主在认证后提供租户、用户、Agent 和会话名。四项中任一项不同就使用独立历史。下面的例子先为一位用户填入一轮对话，两个用户随后共享同一个 Agent 和外部会话名。

```java
var store = new InMemorySessionStore();
var model = ScriptedChatModel.of(ModelResponse.text("西湖"), ModelResponse.text("请告诉我目的地"));
var spec = AgentSpec.builder().name("guide").model(model).build();
var alice = new RunIdentity("team", "alice");
var bob = new RunIdentity("team", "bob");
var home = new SessionKey(alice, "guide", "home");
store.append(home, 0, List.of(Message.user("去杭州"), Message.assistant("好")));
try (var runtime = AgentRuntime.builder().sessionStore(store).build()) {
    for (var user : List.of(alice, bob)) {
        var input = RunRequest.builder().identity(user).sessionId("home").input("推荐一个景点").build();
        var result = runtime.run(spec, input);
        System.out.println(result.status() + " " + model.calls().getLast().request().messages().size());
    }
}
```

两次输出分别为 `COMPLETED 3` 和 `COMPLETED 1`。未配置存储时运行从空历史开始。配置后，每次运行在第一步前只加载一次，完整的历史放在 Agent 指令和当前输入之间。返回值为空、归属不符或读取异常会在发送前以 `SESSION_LOAD_ERROR` 结束。排队期间已取消或调用额度为零时不读取。

宿主可以用 `store.load(key)` 获取不可变快照，按快照版本追加完整的消息组。系统指令、缺少结果或乱序的工具组会被拒绝。内存实现的 `store.clear(key, version)` 清空该会话并递增版本。即使内容为空也会保留键和版本，旧版本追加将抛出 `SessionConflictException`。运行时关闭不会清空宿主存储。内存存储适合本地试验，宿主自行管理容量和生命周期。见[会话隔离测试](src/test/java/io/github/nondirectional/nonchain/agent/SessionScopeTest.java)和[快照与清理测试](src/test/java/io/github/nondirectional/nonchain/agent/InMemorySessionStoreTest.java)。

回答确定后，运行时按读取时的版本一次追加本次用户输入、已接收并进入步骤的转向、模型回答和完整工具组。之前的历史、系统和 Skill 指令、内置收尾提示、思考与 UI 通知不会重复写入。存储是有权持有原始交互的宿主组件，独立于 Trace。私密模式也会按配置提交，宿主须对同一会话的后续访问和发送持续执行隐私限制。当前运行的录制许可不会把以前的历史正文交给脱敏回调。

成功时存储恰好递增一个版本，在持久化完成后才返回新版本。写入期间句柄仍显示 `RUNNING`，但控制入口已关闭。迟到的取消和转向返回 `false`。流式正文和模型结束事件都不能当作提交凭证。只有 `COMPLETED` 表示答案和必需写入均已确认。

- 旧版本写入以 `FAILED` 和 `SESSION_CONFLICT` 结束，未写入本次批次。
- 版本耗尽、存储异常或回执版本不符时返回 `SESSION_WRITE_ERROR`。如果存储已提交而回执丢失，原始操作可能已生效。先按会话和运行记录核对实际结果，框架不会自动重试。
- 超限、取消和未正常结束的回复不追加会话。已生成的正文、步骤和用量仍可从结果核查。参见[并发与提交测试](src/test/java/io/github/nondirectional/nonchain/agent/SessionCommitTest.java)。

## 每次运行加载一次动态资料

在运行时配置 `contextProvider`。加载器用宿主核实的 `RunContext` 获得运行 ID、身份、会话键、取消信号和类型化资源。共享加载器须支持并发，每次运行独立返回一份 `ContextSnapshot`。下面的例子用同一会话提出两个问题，第二次更新参考资料，历史只保留两次问答。

```java
var preference = ResourceKey.of("preference", String.class);
var model = ScriptedChatModel.of(ModelResponse.text("绿茶"), ModelResponse.text("咖啡"));
var spec = AgentSpec.builder().name("desk").model(model).instructions("简短回答").build();
var identity = new RunIdentity("team", "alice");
var sessions = new InMemorySessionStore();
try (var app = AgentRuntime.builder().sessionStore(sessions)
        .contextProvider(host -> ContextSnapshot.of("只按用户已确认的偏好作答",
            List.of(host.require(preference)))).build()) {
    for (var value : List.of("绿茶", "咖啡")) {
        var request = RunRequest.builder().identity(identity).sessionId("home")
            .resource(preference, value).input("我喜欢什么？").build();
        System.out.println(app.run(spec, request).output());
    }
    System.out.println(sessions.load(new SessionKey(identity, "desk", "home")).transcript().entries().size());
}
```

脚本模型依次回答 `绿茶`、`咖啡`，最后输出 `4`。工具和模型主动复述资料时，复述部分属于真实交互，会按会话策略保存。宿主应限制资料的加载、使用与后续读取。

- 运行获准、调用额度充足且会话可用后，先检查模型配置和公开能力是否同时支持 `PRIVATE_CONTEXT`，流式还须支持 `STREAMING`。不支持时零加载、零发送。加载器应返回有效快照，没有资料时用 `ContextSnapshot.empty()`。空值和读取异常以 `CONTEXT_LOAD_ERROR` 结束。
- 第一个参数只放平台控制的指令。用户文件、偏好与检索结果放在第二个参数中，相关性高的排在前面。每轮保留平台规则和 Agent 指令的优先级，模型不能接收多条系统消息时按此顺序合并。参考资料用独立用户消息中的 JSON 字符串数组传递。接下来依次是会话历史与本次交互，Skill 指令只在完整工具组之后插入。消息中的角色标记不会授予工具权限。
- 即使快照为空，启用提供器的整次运行也按私密请求处理。禁止原始诊断、Trace 正文录制与适配器的请求和响应观察器。显式授权的 `onText`、`onThinking` 和 `onNotice` 仍可用。模型准备阶段只允许在本次原始用户输入内部规范化文本或图片。可信指令与参考资料、历史、工具组、Skill、转向和收尾消息都要保留原内容和位置。准备或调用阶段抛出的普通异常以 `MODEL_ERROR` 结束。UI 通知不写入交互或可回放的进度事件。

参见[资料加载与撤权](src/test/java/io/github/nondirectional/nonchain/agent/ContextProviderTest.java)、[每轮组装与历史](src/test/java/io/github/nondirectional/nonchain/agent/ContextAssemblyTest.java)和[本地兼容端点的错误回归](../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/ProviderPrivacyTest.java)。

## 让用户在新会话沿用偏好

工作空间和长期记忆都按租户、用户和 Agent 分开，同一用户换会话时可以沿用。`PersonalContext` 只读取宿主选中的资料，先按指定顺序放入偏好，再放入文件。两类资料都进入不可信的参考消息，不会自动写进新会话。

下面的宿主只批准 Alice 在 `home` 把饮品偏好设为绿茶。另开 `new` 会话后，脚本模型实际检查第二个请求中的偏好和会话边界。

```java
var owner = new RunIdentity("demo", "alice");
var key = ResourceKey.of("preferences", LongTermMemory.class);
var memory = LongTermMemory.inMemory((ctx, op, name) ->
    ctx.identity().equals(owner) && ctx.session().agentId().equals("personal") && name.equals("drink")
    && (op == PersonalDataPolicy.Operation.RECALL
        || op == PersonalDataPolicy.Operation.REMEMBER && ctx.session().sessionId().equals("home")));
var personal = PersonalContext.builder().memory(key, "drink").build();
var model = ScriptedChatModel.builder().reply(ModelResponse.tools(List.of(
    new ToolCall("save", "remember", """
        {"key":"drink","expectedVersion":0,"text":"绿茶"}
        """)))).reply(ModelResponse.text("已记住")).respond(call -> {
    var messages = call.request().messages();
    if (messages.size() != 3 || !messages.get(1).text().contains("绿茶")) {
        throw new IllegalStateException("没有取得独立会话中的偏好");
    }
    return ModelResponse.text("绿茶");
}).build();
var assistant = AgentSpec.builder().name("personal").model(model).tools(personal.rememberTool()).build();
var sessions = new InMemorySessionStore();
try (var app = AgentRuntime.builder().sessionStore(sessions).contextProvider(personal)
        .authorization(a -> a.context().session().equals(new SessionKey(owner, "personal", "home"))
            && a.toolName().equals("remember") && a.target().filter("drink"::equals).isPresent()
            && (a.discovery() || "绿茶".equals(a.arguments().get("text"))
                && "0".equals(a.arguments().get("expectedVersion").toString()))).build()) {
    var first = app.run(assistant, RunRequest.builder().identity(owner).sessionId("home")
        .resource(key, memory).input("记住我偏好绿茶").build());
    if (first.status() == RunStatus.COMPLETED) {
        var next = app.run(assistant, RunRequest.builder().identity(owner).sessionId("new")
            .resource(key, memory).input("我喜欢喝什么？").build());
        System.out.println(next.status() + " " + next.output());
    }
}
model.assertExhausted();
```

输出 `COMPLETED 绿茶`。工具注册与资料读取互相独立。只需召回时可以省去工具。开放修正或遗忘时，分别注册 `rememberTool()`、`forgetTool()`，随时复核用户对具体操作、目标、版本与内容的同意。实际应用从已验证的宿主请求取得授权，不能凭模型生成的参数判断是否已有同意。

- 读取用户文件时创建 `ResourceKey.of("files", Workspace.class)`，在同一构造器上加 `.workspace(files, "SOUL.md", "USER.md", "MEMORY.md")`，并在每次请求绑定原键和存储。`Workspace.inMemory(policy)` 只操作逻辑文本文件。路径区分大小写，以斜杠分段。每段可用字母、数字、下划线、短横线和非首尾的点，须符合 Unicode NFKC。路径最长 1024 个 Java 字符，单段和偏好键最长 255 个。文件名列表仅显示同时允许列出和读取的现有文件。真实文件系统适配器还须独立限制物理根目录与符号链接。
- 绑定任一存储即启用私密模式。`RunContext.privateContext()` 返回实际限制。读取被拒、返回的所有者或名称不符、缺少配置的资源时，资料加载以 `CONTEXT_LOAD_ERROR` 结束。普通工具读取文件、偏好和列表时，存储策略执行前后、格式化和交付前都会复核本次工具的发现权限和具体调用权限。处理器退出后只读视图也不能继续读取。自定义存储在返回个人资料前须检查 `context.canReadPersonalData()` 及自身授权。工具中单独读取文件或偏好被拒绝时，即使处理器捕获异常，内存实现仍保留原拒绝码并跳过后置改写。副作用处理器若因读取异常退出，仍按外部操作结果未知处理。列出文件时逐项过滤，隐藏的名称不影响可见条目。操作授权失败不能通过版本或写入结果探测原值。工具权限和存储权限分别检查，任一拒绝都无法写入。内存实现用于进程内验证，宿主管理生命周期、容量、持久化和清理。
- `VersionedText` 为不可变快照，包含版本、作用域和名称。有值时还包含来源会话名和运行 ID。新名称版本为零，每次变更只接受当前版本，成功递增一次。清空后正文和来源消失，版本继续前进。文件操作使用 `write`、`delete`，偏好操作使用 `remember`、`forget`。并发冲突时工具返回 `VERSION_CONFLICT`。核实新状态和意图后再处理，不能盲目重放。会话提交和偏好更新各自生效。遗忘偏好不清理旧会话中的真实交互。摘要不会自动成为偏好。
- 自定义写入工具须声明 `withSideEffects()`。漏掉声明时，内存存储拒绝写入，回执为 `TOOL_DENIED`，不进入后置处理。单独返回同名业务文本仍是成功。操作标识可用于核对状态，只有实际执行中的处理器持有写权限。自定义存储向授权策略传入 `context.withoutToolAccess()`，只读视图保留身份、资源、私密状态、取消信号和本次处理器的拒绝记录，不能让策略回调借用处理器进行另一笔写入。内存实现会保留工具或存储在写入时的首次拒绝。内置工具也保留自定义适配器明确返回的拒绝和资源缺失码 `TOOL_NOT_AVAILABLE`。内存存储在更新前观察到取消会安全返回，处理器正常返回时记录 `RETURNED`，动作和运行均为 `CANCELLED`。主动拒绝为 `TOOL_DENIED`，授权异常为 `TOOL_AUTH_ERROR`。后续查询恢复允许也不能抹掉拒绝或让后置处理器改写结果。存储提交前要检查 `ToolContext.canUpdatePersonalData()`、当前存储授权和预期版本。宿主负责在受理时保证授权与写入的一致性，跨服务读取没有原子保证。内存实现每次原子更新一项，多项读取不构成事务。

参见[并发召回](src/test/java/io/github/nondirectional/nonchain/agent/PersonalContextTest.java)、[文件权限](src/test/java/io/github/nondirectional/nonchain/agent/WorkspaceTest.java)、[版本与遗忘](src/test/java/io/github/nondirectional/nonchain/agent/LongTermMemoryTest.java)、[写入撤权和恢复](src/test/java/io/github/nondirectional/nonchain/agent/MemoryUpdateTest.java)、[临时撤权](src/test/java/io/github/nondirectional/nonchain/agent/WritePermitTest.java)、[读取与列表](src/test/java/io/github/nondirectional/nonchain/agent/PersonalReadTest.java)、[读取撤权](src/test/java/io/github/nondirectional/nonchain/agent/PersonalReadAccessTest.java)、[隐私保护](src/test/java/io/github/nondirectional/nonchain/agent/PersonalPrivacyTest.java)和[实际请求](../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/ProviderPersonalContextTest.java)。

## 每轮检查上下文预算

模型窗口为 8192，预留输出 1024，可用输入为 7168。下面用固定计数演示边界。实际应用应提供适配该协议的估算器，例如 [Jtokkit 适配器](../integrations/nonchain-jtokkit/README.md)。

```java
var model = ScriptedChatModel.of(ModelResponse.text("完成"));
var spec = AgentSpec.builder().name("reader").model(model).build();
var request = RunRequest.builder().identity(new RunIdentity("org", "alice"))
    .sessionId("files").input("只比较工期").build();

for (long count : List.of(7168L, 7169L)) {
    var budget = TokenBudget.reserveOutput(1024, (active, settings, prepared, streaming) -> count);
    try (var app = AgentRuntime.builder().tokenBudget(budget).build()) {
        var result = app.run(spec, request);
        var estimate = result.estimates().getLast();
        System.out.println(result.status() + " " + estimate.inputTokens() + "/" + estimate.inputLimitTokens());
    }
}
model.assertExhausted();
```

只发送第一次请求。依次输出 `COMPLETED 7168/7168` 和 `BUDGET_EXCEEDED 7169/7168`。估算记录在 `result.estimates()` 中，包含被拒绝的有效计量。`usage()` 单独保留已完成调用的实际用量。未启用预算时不计量，窗口放宽并且仍具备所需能力时可继续运行。

- 模型配置和实时声明都要提供窗口并支持 `MEASURABLE_INPUT`。从两者较小的窗口扣除完整预留，再与估算值比较。即使预留无效、配额为零或会话读取失败，结果与 Trace 也记录这个较小窗口。任一窗口未知时两处都显示未知。实际输出上限取预留、已配置默认值和两处已知输出上限中的最小值，只应用于本次请求。
- 每次预检都先准备模型消息。估算器接收实际模型、本轮配置快照、只读请求和流式标志。按快照选择编码，避免重新读取模型时恰好遇到一次配置切换。它是受信宿主代码，即使输入私密也会读到正文。请计入消息分段、工具 Schema、协议开销和图片等内容。估算器必须可并发调用，无法计量时应抛出异常。
- 未开启压缩或压缩后仍超限的请求不产生 `ModelStarted` 或模型 Trace，保留已完成的步骤与外部操作记录，不重放工具、不追加未完成的会话尾部。估算器或开始事件返回后，若模型声明、工具或 Skill 授权不再适用，停止发送。调用次数配额仍独立生效。
- 工具和 Skill 的授权查询有可能阻塞。向准备函数、估算器或模型移交输入前，先核对授权，再读取配置和能力，最后复核授权，以免读模型声明期间撤销的 Skill 正文仍被交付。模型声明与权限查询须无副作用。独立服务之间没有原子快照。宿主与模型服务须在受理请求时保证配置和授权仍然有效，尤其要处理最后一次授权查询期间发生的配置变更。

| 情况 | 结果 |
| --- | --- |
| 输入估算超过可用上限 | `BUDGET_EXCEEDED`，可查看本轮估算和上限 |
| 缺少计量能力、准备期间更换模型或改变预留上限 | `FAILED`，`MODEL_INPUT_UNMEASURABLE` |
| 窗口未知 | `FAILED`，`CONTEXT_WINDOW_UNAVAILABLE` |
| 预留大于或等于窗口 | `FAILED`，`INVALID_TOKEN_BUDGET`。非正值在构造时拒绝 |
| 估算器返回负数或抛出非致命异常 | `FAILED`，`TOKEN_ESTIMATE_FAILED`，原异常不进入诊断 |

见[预算边界](src/test/java/io/github/nondirectional/nonchain/agent/TokenBudgetTest.java)、[授权查询与窗口切换](src/test/java/io/github/nondirectional/nonchain/agent/TokenBudgetGateTest.java)、[并行工具与恢复](src/test/java/io/github/nondirectional/nonchain/agent/SideEffectRecoveryTest.java)和[本地协议验证](../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/ProviderBudgetTest.java)。

## 超限时压缩工作副本

压缩默认关闭。宿主可以指定有权读取旧会话和工具交互的摘要模型。下面给旧会话保存一轮对话，允许将它摘要，模拟压缩前后的输入计量。

```java
var model = ScriptedChatModel.of(ModelResponse.text("工期为 30 天"));
var summary = ScriptedChatModel.of(ModelResponse.text("甲项目工期 30 天"));
var sessions = new InMemorySessionStore();
var key = new SessionKey(new RunIdentity("org", "alice"), "reader", "files");
var old = Message.user("项目明细".repeat(2000) + "工期 30 天");
sessions.append(key, 0, List.of(old, Message.assistant("已读")));
var budget = TokenBudget.reserveOutput(1024, (active, config, prepared, streaming) ->
    active == summary ? 6000 : prepared.messages().contains(old) ? 8100 : 4100);
var spec = AgentSpec.builder().name(key.agentId()).model(model).build();
var request = RunRequest.builder().identity(key.identity()).sessionId(key.sessionId())
    .input("只回答工期").modelCallBudget(2).build();
try (var app = AgentRuntime.builder().sessionStore(sessions).tokenBudget(budget)
        .contextCompactor(ContextCompactor.incremental(summary).keepRecentTurns(0)).build()) {
    var result = app.run(spec, request);
    System.out.println(result.status() + " " + result.estimates().stream()
        .map(TokenEstimate::inputTokens).toList());
    System.out.println(sessions.load(key).transcript().entries().getFirst().equals(old));
}
summary.assertExhausted();
model.assertExhausted();
```

输出 `COMPLETED [8100, 4100]` 和 `true`。主模型只收到符合预算的工作副本。下一次运行仍从原始记录组装。

1. 主请求超限时先从末尾按批移除相关性较低的参考资料，再精简较早历史及本次已完成工具组中的长结果。`toolExcerpt(2048)` 默认保留首尾合计 2048 个 Unicode 码点，另加省略标识。调用、结果顺序和短回执保留。
2. 仍超限才更新摘要。默认保留最近两轮历史，遇到图片后停止选取历史前缀。平台和 Agent 指令、当前输入、转向、Skill 正文与收尾指令不交给摘要器。请将必须逐字保留的历史约束显式设为宿主规则。摘要只包含上次摘要与新增的较早完整历史、已完成工具组所提供的信息，带覆盖范围和来源角色，按不可信用户资料处理。它不会写入会话，也不能授予权限。
3. 每次缩减都重新准备和计量主请求。`maxPasses(8)` 默认每个主请求最多缩减八次，其中至多一次尝试摘要。摘要使用独立的非流式请求，不带工具，不递归压缩。默认沿用主预算的估算器和预留量，按摘要模型自身窗口检查，也可以用 `incremental(summary, summaryBudget)` 另行指定。在准备、估算或发送摘要请求前，先检查摘要模型声明，复核主请求，再核对摘要模型声明、授权和取消。模型服务应在受理时再次保证权限与声明有效。两种调用都消耗 `modelCallBudget`，摘要前须为主请求留一次额度。
4. 摘要异常、超限、未完整结束或不能使请求符合预算时，保留上次有效摘要，按 `BUDGET_EXCEEDED` 退出。主请求准备、估算、授权和取消仍适用原有规则。全程按私密请求处理。`estimates()` 只记录主请求各次有效计量，`usage()` 汇总两种调用的实际用量，有缺失时保持未知。`CompactionStarted`、`CompactionFinished` 和 `COMPACTION` Trace 提供计量、次数、耗时与结果，不提供正文。

导入已结束的旧历史时，可以在副本上调用 `ContextWindow.lastMessages(history, count)` 或 `ContextWindow.lastTokens(history, limit, cost)`。两者先为全部系统指令留出空间，再保留能装下的最近完整消息组，剔除孤立、缺失或反序的工具回执及其破损调用组。系统指令单独超限时拒绝。当前输入和待执行调用须单独保留。此处的消息成本不含完整请求开销，发送前仍须计量。正式会话和模型请求继续严格校验工具配对。

参见[历史窗口](src/test/java/io/github/nondirectional/nonchain/agent/ContextWindowTest.java)、[压缩顺序](src/test/java/io/github/nondirectional/nonchain/agent/ContextCompactionTest.java)、[连续摘要与失败退出](src/test/java/io/github/nondirectional/nonchain/agent/IncrementalSummaryTest.java)、[撤权与取消](src/test/java/io/github/nondirectional/nonchain/agent/CompactionGuardTest.java)、[两个模型的声明变化](src/test/java/io/github/nondirectional/nonchain/agent/SummaryHandoffTest.java)、[并发隔离](src/test/java/io/github/nondirectional/nonchain/agent/CompactionIsolationTest.java)和[本地协议验证](../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/ProviderCompactionTest.java)。

## 给子任务分配工作

用 `delegates(writer)` 注册一个独立 Agent。可把父模型的同一实例交给它，也可以按目标指定模型、工具和步数。前台委派默认等待，用原调用 ID 回填正文。下面的例子为写作任务单独开放本次运行的参考资料。

```java
var writerModel = ScriptedChatModel.of(ModelResponse.text("周五完成演示。"));
var writer = AgentSpec.builder().name("writer").model(writerModel)
        .instructions("只起草周报，不发送邮件。").maxSteps(2).build();
var draft = Delegation.to(writer).description("起草周报").inheritContext().build();
var planner = ScriptedChatModel.of(
        ModelResponse.tools(List.of(new ToolCall("draft", DelegationCatalog.DELEGATE, """
                {"target":"writer","task":"用一句话概括本周进度"}
                """))),
        ModelResponse.text("周报草稿已就绪。"));
var office = AgentSpec.builder().name("office").model(planner).delegations(draft).build();
var request = RunRequest.builder().identity(new RunIdentity("org", "alice"))
        .sessionId("week").input("准备周报").build();
try (var runtime = AgentRuntime.builder()
        .contextProvider(ctx -> ContextSnapshot.of("", List.of("周五完成演示")))
        .authorization(access -> access.toolName().equals(DelegationCatalog.DELEGATE)
                && access.target().filter("writer"::equals).isPresent()).build()) {
    var result = runtime.run(office, request);
    var child = result.children().getFirst();
    if (result.status() != RunStatus.COMPLETED || child.status() != RunStatus.COMPLETED
            || !result.runId().equals(child.link().parentRunId())) {
        throw new AssertionError("委派未完成");
    }
    System.out.println(result.output());
}
```

- **定义与授权**　委派目标必须有自己的指令。仅支持一层。`delegate_to_subagent` 仅列出获准的目标和公开描述，缺省描述为目标名。将 `target`、`task` 和可选的 `background` 作为参数。授权回调按工具名和目标检查发现、原始参数、实际绑定参数，再用 `childRunId()` 核对本次运行的记录。子工具的 `context().origin()` 带可信父子关联，仍须同时通过运行时和 `Delegation` 的授权。父级前置拦截器可以拒绝委派，子级拦截器只处理子工具。执行还须符合本轮发现的范围。发现后新授予的权限要到下一轮才可用。
- **启动前撤权**　尝试回调、前置拦截器与开始事件返回后都要重新检查权限。登记前被拒绝不会创建子记录。登记后在排队期间被撤权的任务保留提交事实和零步骤取消终态，子模型与子工具均不执行。
- **继承与恢复**　身份、资源绑定、会话名、取消信号和私密要求来自父任务。每个子任务有自己的 Agent 名和运行 ID。默认不传入父级资料。`inheritContext()` 只开放当次参考内容。`selectHistory(messages -> messages)` 会把父级真实交互提供给尚无历史的子会话，实际使用时应按需筛选。只保留选择器输入中的原消息，按原顺序排列，工具回执必须与原调用完整配对。`resumeWith(store)` 只追加子任务自己的真实交互。被选取的当次交互仍受原委派授权约束，在选择、摘要、模型准备和发送时复核。父级用户角色的 Skill 另用 `inheritUserSkills("guide")` 逐个开放，使用前复核双方权限。
- **排队与并发**　`"background":true` 先回填子运行 ID。压缩保留完整 ID，若仍超限则停止发送。每个父运行按入队顺序补位，`maxParallelChildren(2)` 允许同时运行两个后台任务，默认值为 1。该上限独立于工具并行度和异步父运行上限。前台委派仍按工具组调度。开启并发后，模型、处理器和回调都须支持并发访问。
- **查询与转向**　按目标分别授权 `get_subagent_result` 与 `steer_subagent`。两者都用 `runId` 查本次父运行的后台记录，复核原委派和当前控制请求。查询权限可能阻塞，运行时会按原委派、当前控制的顺序再次核对，以具体控制权限作最后确认。两次查询无法锁定外部授权状态，宿主仍须在实际受理时保证一致性。默认查询未完成任务会得到 `PENDING` 或 `RUNNING`，加上 `"waitForCompletion":true` 可等待结果。转向另传非空 `message`，接受时返回 `ACCEPTED`。消息按用户角色进入该子任务下一轮预算检查，超限则不发送。`RunHandle.steer` 只影响父任务。
- **单次交付**　首次获取终态时用获取调用的 ID 配对，后续获取返回 `TOOL_TARGET_NOT_FOUND`。父模型返回文本时，尚未领取的结果按原始步骤和位置以不可信用户资料进入工作副本，后续请求重新计量。显式获取的回执属于真实交互。父级后置拦截器按获取工具处理显式成功结果，按委派工具处理隐式成功结果。子任务未成功时只回填状态，授权拒绝只回填公开码。显式获取的结果在后续使用时持续复核原委派和获取权限。
- **交付时撤权**　在写入前拒绝转向时，消息不会进入子任务。只拒绝本次获取且尚未领取时，其他获准请求仍可领取。进入后置处理后撤权会丢弃正文，不会再隐式交付。撤销原委派后，显式获取和隐式收集都不能交付正文。显式拒绝事件关联获取调用，隐式拒绝通过 `RunEvent.ToolDenied` 关联原委派的步骤和组内位置，不重复发出工具开始和结束事件。
- **超时与退出**　`backgroundWaitTimeout(Duration)` 默认为 60 秒。一次显式等待超时会返回失败 `TIMEOUT`，仍可再取。父级收集整批结果共用一个截止时间，到期后保留已完成的结果，阻止余下排队任务启动，通知在途工作停止。父级取消、额度不足或异常退出也会清理队列。后台复核父权限时保留父身份，授权回调可用 `access.context().cancellation()` 观察本次子任务和父任务的停止信号。父运行等工作线程实际退出后才发布终态，宿主若忽略取消信号，实际耗时可能超过设定值。已发生的外部操作仍按子运行回执核对。
- **观察与用量**　登记委派后整个运行树按私密输入处理，模型需要支持 `PRIVATE_CONTEXT`。父级业务监听只接收自己的事件。按需用请求的 `onChildProgress(...)` 订阅安全元数据，空事件表示已提交。排队时被取消的任务只报告零步骤取消终态，开启 Trace 时保留关联的子根。多个子任务的通知可并发。父动作和子 Trace 通过 `ChildLink` 的两个运行 ID、步骤和组内位置关联，按各自会话键读取。每次运行有独立的 `modelCallBudget`，父结果的 `usage()` 已合计父子实际调用，缺失或溢出时保持未知。发送前被预算拒绝的请求不会抹掉其他调用的已知用量。

下面的离线示例先派发后台任务，再用返回的运行 ID 领取结果。宿主对同一目标分别开放委派和获取权限。

```java
var writer = AgentSpec.builder().name("writer").instructions("只起草周报")
        .model(ScriptedChatModel.of(ModelResponse.text("周五演示"))).build();
var planner = ScriptedChatModel.builder()
        .reply(ModelResponse.tools(List.of(new ToolCall("start", DelegationCatalog.DELEGATE, """
                {"target":"writer","task":"起草一句话","background":true}
                """))))
        .respond(call -> {
            var id = call.request().messages().getLast().text();
            return ModelResponse.tools(List.of(new ToolCall("read", DelegationCatalog.GET_RESULT, """
                    {"runId":"%s","waitForCompletion":true}
                    """.formatted(id))));
        }).reply(ModelResponse.text("已收到草稿")).build();
var office = AgentSpec.builder().name("office").model(planner).delegates(writer).build();
var input = RunRequest.builder().identity(new RunIdentity("org", "alice"))
        .sessionId("week").input("准备周报").build();
var allowed = Set.of(DelegationCatalog.DELEGATE, DelegationCatalog.GET_RESULT);
try (var app = AgentRuntime.builder().maxParallelChildren(2)
        .backgroundWaitTimeout(java.time.Duration.ofSeconds(10))
        .authorization(a -> allowed.contains(a.toolName()) && a.target().filter("writer"::equals).isPresent())
        .build()) {
    var result = app.run(office, input);
    var reply = result.steps().get(1).toolResults().getFirst();
    if (result.status() != RunStatus.COMPLETED
            || !reply.equals(new ToolAction("read", new ToolResult.Success("周五演示")))) {
        throw new AssertionError("领取失败");
    }
    planner.assertExhausted();
}
```

参见[排队和转向](src/test/java/io/github/nondirectional/nonchain/agent/BackgroundQueueTest.java)、[并发获取和交付](src/test/java/io/github/nondirectional/nonchain/agent/BackgroundDeliveryTest.java)、[委派与终态](src/test/java/io/github/nondirectional/nonchain/agent/ChildRunTest.java)、[历史与权限](src/test/java/io/github/nondirectional/nonchain/agent/ChildRunContextTest.java)和[实际发送前取消](../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/DelegatedModelCancellationTest.java)。

## 持久化交互

`TranscriptCodec` 的 JSON 格式版本为 1，与 `Session.version()` 的并发版本分开。下面的例子保存一组工具调用和回执。

```java
var call = new ToolCall("q1", "lookup", "{}");
var transcript = new Transcript(List.of(
    Message.user("有空位吗"),
    Message.assistant("", List.of(call)),
    Message.toolResult("q1", "有"),
    Message.assistant("有空位")));
String json = TranscriptCodec.encode(transcript);
System.out.println(TranscriptCodec.decode(json).equals(transcript));
```

此例输出 `true`。单消息用 `encodeMessage` 和 `decodeMessage`，可以单独编解码系统消息和工具回执。逐条恢复的消息要通过 `new Transcript(entries)` 验证完整分组，系统消息仅用于受信配置。编解码保留文本分段、URL 引用、内联图片的媒体类型与 Base64 字节，以及原始工具参数，期间不会请求图片地址。单个字符串上限为 20,000,000 个 UTF-16 代码单元，包含图片编码后的字符串。存储与传输须保护原文。

解码拒绝没有格式版本、版本未知、字段重复、额外字段、消息角色不符或尾随数据的输入。导入旧记录前由宿主核对来源、归属和可见性，不能只补一个版本号。见[格式与错误边界测试](src/test/java/io/github/nondirectional/nonchain/agent/TranscriptCodecTest.java)。

## 运行时的边界

- `AgentSpec.name` 是稳定的 Agent 标识。同一个租户、用户和会话下，需要分开保存历史的 Agent 应使用不同名称。默认普通步数 10，收尾额度 3，设为 0 可禁用收尾。
- 每次调用提供独立 `RunRequest`。租户和用户来自宿主的认证结果，会话名由宿主校验。用户输入只接受用户角色，图片可用 `input(Message.user(...))` 传入。不得从模型消息推导身份或覆盖指令。
- `SessionKey` 按租户、用户、Agent、会话名逐项比较。`Session` 是带版本的只读快照。配置会话存储后，运行时按加载时的版本批量追加。
- 每个 `Run` 拥有独立的运行 ID 和步骤进度。可在请求上设置 `privateContext(true)` 与 `cancellation(token)`。宿主共享的模型和外部取消信号仍由宿主管理。
- 发送前会按模型配置和公开能力分别检查原请求与准备后的请求。例如，模型将文本引用转换为图片时，两处都要声明支持图片。自定义模型的 `prepare` 可以调整消息，但必须保留私密标记、原取消信号对象、工具范围、调用记录和输出约束，否则运行在发送前结束。
- 先检查 `result.status()`。失败时 `failure()` 只给出公开分类。缺少用量、调用中断或合计溢出时 `usage()` 为空。`output()` 和 `steps()` 含原始内容，只能交给有权查看该次运行的人。宿主可用 `AgentRuntime.builder().diagnostics(...)` 接收运行 ID 和原始异常。异常可能含敏感内容，私密运行禁用此通道。

## 判断运行是否结束

| 终态 | 触发条件 |
| --- | --- |
| `COMPLETED` | 回答正常结束且已确认必需的会话写入，最后一个允许的请求也能成功 |
| `STEP_LIMIT_REACHED` | 仍需下一步，普通轮次和收尾轮次已经用完 |
| `BUDGET_EXCEEDED` | `modelCallBudget` 次数配额已耗尽，或本轮输入超出 Token 预算 |
| `CANCELLED` | 取消信号生效，后续步骤不再启动 |
| `FAILED` | 会话读写、动态资料加载、预算配置与估算、外部操作记录或模型调用异常，外部操作结果未知，或模型未正常停止 |

普通轮次结束且仍需继续时，只在第一轮收尾前追加一次收尾提示。调用配额包括收尾轮和实际摘要调用，和上下文 Token 预算分开计算。步数和调用配额同时耗尽时返回 `STEP_LIMIT_REACHED`。

模型请求工具时，`step.toolResults()` 按原调用 ID 和顺序提供结构化结果，整组回填后才发送下一次请求。缺少授权时返回 `ToolResult.Denied` 与公开码 `TOOL_NOT_AVAILABLE`。成功的字符串直接回填，其他允许的业务值以 JSON 回填。

从仓库根目录运行 `mvn -f nonchain-parent/pom.xml -pl :nonchain-agent -am clean test`。参见[定义与快照](src/test/java/io/github/nondirectional/nonchain/agent/RunDefinitionTest.java)、[单轮边界](src/test/java/io/github/nondirectional/nonchain/agent/SingleStepTest.java)、[并发隔离](src/test/java/io/github/nondirectional/nonchain/agent/RunIsolationTest.java)、[多轮与工具](src/test/java/io/github/nondirectional/nonchain/agent/RunLoopTest.java)和[终态测试](src/test/java/io/github/nondirectional/nonchain/agent/RunTerminationTest.java)。会话存储的进度见[路线图](../docs/overview/refactor-1.0.md)。
