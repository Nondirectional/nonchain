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

## 运行时的边界

- `AgentSpec.name` 是稳定的 Agent 标识。同一个租户、用户和会话下，需要分开保存历史的 Agent 应使用不同名称。默认普通步数 10，收尾额度 3，设为 0 可禁用收尾。
- 每次调用提供独立 `RunRequest`。租户和用户来自宿主的认证结果，会话名由宿主校验。用户输入只接受用户角色，图片可用 `input(Message.user(...))` 传入。不得从模型消息推导身份或覆盖指令。
- `SessionKey` 按租户、用户、Agent、会话名逐项比较。`Session` 是带版本的只读快照。当前单轮入口使用空快照，不跨调用保存历史。
- 每个 `Run` 拥有独立的运行 ID 和步骤进度。可在请求上设置 `privateContext(true)` 与 `cancellation(token)`。宿主共享的模型和外部取消信号仍由宿主管理。
- 发送前会按模型配置和公开能力分别检查原请求与准备后的请求。例如，模型将文本引用转换为图片时，两处都要声明支持图片。自定义模型的 `prepare` 可以调整消息，但必须保留私密标记、原取消信号对象、工具范围、调用记录和输出约束，否则运行在发送前结束。
- 先检查 `result.status()`。非正常停止可能带来部分输出。失败时 `failure()` 只给出公开分类，缺少用量时 `usage()` 为空。`output()` 和 `steps()` 含原始内容，只能交给有权查看该次运行的人。

从仓库根目录运行 `mvn -f nonchain-parent/pom.xml -pl :nonchain-agent -am clean test`。参见[定义与快照](src/test/java/io/github/nondirectional/nonchain/agent/RunDefinitionTest.java)、[单轮结果](src/test/java/io/github/nondirectional/nonchain/agent/SingleStepTest.java)和[并发隔离](src/test/java/io/github/nondirectional/nonchain/agent/RunIsolationTest.java)。多轮、工具和会话存储的进度见[路线图](../docs/overview/refactor-1.0.md)。
