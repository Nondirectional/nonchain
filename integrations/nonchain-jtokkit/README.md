# 用 Jtokkit 估算模型输入

引入 `nonchain-jtokkit` 即可使用适配器。模块依赖 `nonchain-model`，应用按需再引入 `nonchain-agent` 执行预算检查。类型在 `io.github.nondirectional.nonchain.jtokkit` 包中。

```java
var estimator = JtokkitTokenEstimator.ofEncoding("cl100k_base");
System.out.println(estimator.countText("Hello, world!"));
System.out.println(estimator.countText("<|endoftext|>") > 1);
```

输出为 `4` 和 `true`。普通文本中的特殊词元写法按字面量计数。空文本、空消息和空列表分别按零计。`countMessage` 和 `countMessages` 只估算消息，完整请求请使用 `estimate`。

| 入口 | 编码选择 |
| --- | --- |
| `defaults()` | 固定使用 `cl100k_base` |
| `ofEncoding("o200k_base")` | 直接指定编码，适用于使用本地模型别名的应用 |
| `ofModel("gpt-4o")` | 按指定模型名选择固定编码 |
| `forActiveModel()` | 按本次请求绑定的配置快照选择编码。未登记的模型名会导致估算失败 |

`estimate` 计入角色、每个文本分段、工具调用和回执的 ID、名称、参数、完整工具和输出 Schema，以及请求与流式开销。按当前聊天协议为请求预估 12、流式额外 4、每条消息和每段内容各 4、每个函数或结构化输出 8 个 Token 的固定开销，另计对应标签和正文。协议、厂商版本和隐藏开销会影响实际用量，请用真实样本校准。图片和图片 URL 需要专用估算器。

Jtokkit 1.1 的单次文本计数使用 32 位整数。一个 UTF-16 单元最多对应三个 UTF-8 字节，按每个字节最多一个 Token 计算，单段超过 715,827,882 个 UTF-16 单元时会在分词前拒绝，避免计数溢出变成零。非空文本的零计数或超出字节上界的计数也会被拒绝。直接调用会抛出 `ArithmeticException`，Agent 预算检查返回 `TOKEN_ESTIMATE_FAILED`，不发送请求。多段文本的合计使用带溢出检查的 `long`。

参见 [Agent 预算示例](../../nonchain-agent/README.md#每轮检查上下文预算)、[计量回归](src/test/java/io/github/nondirectional/nonchain/jtokkit/TokenEstimatorTest.java)和[本机兼容端点验证](../../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/ProviderBudgetTest.java)。
