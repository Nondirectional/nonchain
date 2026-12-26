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

此例输出 `出发 COMPLETED`。事件依次为运行开始、步骤开始、步骤完成和唯一终态，均使用 `result.runId()`。两个回调在执行线程上按顺序交付，宜尽快返回。监听器抛出的 `RuntimeException` 不改变结果，也不会触发重试。

正文通道会收到各轮的文本增量，排除思考内容、工具参数和结束标记。以最终模型响应确定每一步的结果。成功时 `output()` 为最终答案。中断时可读取当轮已收到的正文，若没有则保留最近一轮可用内容。一次调用只发送了部分正文时，不会增加已完成步骤。

## 运行时的边界

- `AgentSpec.name` 是稳定的 Agent 标识。同一个租户、用户和会话下，需要分开保存历史的 Agent 应使用不同名称。默认普通步数 10，收尾额度 3，设为 0 可禁用收尾。
- 每次调用提供独立 `RunRequest`。租户和用户来自宿主的认证结果，会话名由宿主校验。用户输入只接受用户角色，图片可用 `input(Message.user(...))` 传入。不得从模型消息推导身份或覆盖指令。
- `SessionKey` 按租户、用户、Agent、会话名逐项比较。`Session` 是带版本的只读快照。当前入口使用空快照，不跨调用保存历史。
- 每个 `Run` 拥有独立的运行 ID 和步骤进度。可在请求上设置 `privateContext(true)` 与 `cancellation(token)`。宿主共享的模型和外部取消信号仍由宿主管理。
- 发送前会按模型配置和公开能力分别检查原请求与准备后的请求。例如，模型将文本引用转换为图片时，两处都要声明支持图片。自定义模型的 `prepare` 可以调整消息，但必须保留私密标记、原取消信号对象、工具范围、调用记录和输出约束，否则运行在发送前结束。
- 先检查 `result.status()`。失败时 `failure()` 只给出公开分类。缺少用量、调用中断或合计溢出时 `usage()` 为空。`output()` 和 `steps()` 含原始内容，只能交给有权查看该次运行的人。宿主可用 `AgentRuntime.builder().diagnostics(...)` 接收运行 ID 和原始异常。异常可能含敏感内容，私密运行禁用此通道。

## 判断运行是否结束

| 终态 | 触发条件 |
| --- | --- |
| `COMPLETED` | 获准的最后一轮正常停止也能成功 |
| `STEP_LIMIT_REACHED` | 仍需下一步，普通轮次和收尾轮次已经用完 |
| `BUDGET_EXCEEDED` | 本次请求的 `modelCallBudget` 次数配额已耗尽，0 表示零发送 |
| `CANCELLED` | 取消信号生效，后续步骤不再启动 |
| `FAILED` | 准备或调用异常，或者模型因长度限制等原因未正常停止 |

普通轮次结束且仍需继续时，只在第一轮收尾前追加一次收尾提示。调用配额包括收尾轮，和上下文 Token 预算分开计算。步数和调用配额同时耗尽时返回 `STEP_LIMIT_REACHED`。

模型请求工具时，`step.toolResults()` 按原调用 ID 和顺序提供结构化结果，整组回填后才发送下一次请求。当前公共入口没有注册工具，未提供的工具只返回 `ToolResult.Denied` 与公开码 `TOOL_NOT_AVAILABLE`。循环测试用包内假工具验证成功与拒绝，不会执行外部操作。

从仓库根目录运行 `mvn -f nonchain-parent/pom.xml -pl :nonchain-agent -am clean test`。参见[定义与快照](src/test/java/io/github/nondirectional/nonchain/agent/RunDefinitionTest.java)、[单轮边界](src/test/java/io/github/nondirectional/nonchain/agent/SingleStepTest.java)、[并发隔离](src/test/java/io/github/nondirectional/nonchain/agent/RunIsolationTest.java)、[多轮与工具](src/test/java/io/github/nondirectional/nonchain/agent/RunLoopTest.java)和[终态测试](src/test/java/io/github/nondirectional/nonchain/agent/RunTerminationTest.java)。工具授权和会话存储的进度见[路线图](../docs/overview/refactor-1.0.md)。
