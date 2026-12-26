# 离线模型与工具测试

在已导入 `nonchain-bom` 的应用中，用 Maven 的 `test` 范围引入 `io.github.nondirectional:nonchain-testkit`。本模块只依赖公开模型协议。模型和工具会保留输入供断言，请使用合成数据。

## 重放两轮对话

下面的方法体先让模型调用天气工具，再把结果按原 ID 回填。第二次模型请求走流式入口。省略了模型包、测试包和 `java.util` 的导入。

```java
var schema = new ToolSchema("weather", "查天气", new JsonSchema(Map.of("type", "object")));
var weather = new FakeTool(schema, call -> "22 ℃");
var call = new ToolCall("w1", "weather", "{}");
var model = ScriptedChatModel.of(
        ModelResponse.tools(List.of(call)),
        ModelResponse.text("杭州 22 ℃").withUsage(new TokenUsage(15, 4)));

var input = ModelRequest.user("杭州天气？").toBuilder().tools(List.of(schema)).build();
var first = model.generate(input);
var result = weather.execute(first.toolCalls().getFirst());
var next = input.toBuilder().messages(List.of(
        input.messages().getFirst(), first.asMessage(), result)).build();
var events = new EventRecorder<ModelDelta>();
var answer = model.stream(next, events);

events.assertSequence(List.of(
        new ModelDelta.Text("杭州 22 ℃"), new ModelDelta.Finished(StopReason.STOP)));
weather.assertCallCount(1);
model.assertExhausted();
```

第一轮未提供用量，`first.usage()` 为空。第二轮的 `answer.usage()` 记录输入 15、输出 4。可在 `model.calls().get(1).request()` 检查实际发送的第二轮输入。

## 控制输出与异常

- `builder().reply(response)` 自动依次发送正文、思考内容、工具分片和停止标记。`reply(response, deltas)` 严格重放指定序列，包括由测试自行提供的停止标记。
- `respond(call -> ...)` 动态计算回复。并发调用按进入分发的顺序领取步骤，从 1 编号。用户处理器和监听器可以相互等待，不会占用脚本锁。
- `fail(() -> new IllegalStateException("fixture"), new ModelDelta.Text("片段"))` 在流式路径送出一个片段后抛出异常。同步路径直接抛出异常。
- 分发前被拒绝的请求不占用步骤。已进入的请求即使中断也占用一步。多调会当场触发断言，所有调用结束后用 `assertExhausted()` 检查少调或多调。
- `FakeTool` 检查名称并使用原调用 ID，不进行生产环境的授权或参数校验。事件记录器复制列表，事件对象应当不可变。

从仓库根目录执行 `mvn -f nonchain-parent/pom.xml -pl :nonchain-testkit -am clean test`。完整断言可参考[工具对话测试](src/test/java/io/github/nondirectional/nonchain/testkit/ToolConversationTest.java)和[并发测试](src/test/java/io/github/nondirectional/nonchain/testkit/ScriptConcurrencyTest.java)。
