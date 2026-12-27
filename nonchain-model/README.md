# 类型安全的结构化输出

Java 21 应用导入 [BOM](../nonchain-bom/pom.xml) 后，只需声明 `io.github.nondirectional:nonchain-model` 并提供一个支持 `STRUCTURED_OUTPUT` 的 `ChatModel`。模型层使用 Jackson Core 读 JSON。公开接口只暴露 Java 和 Nonchain 类型。实际服务接入见[兼容端点](../providers/nonchain-openai/README.md)。

## 一次调用得到记录

以下是方法体片段，使用 `io.github.nondirectional.nonchain.model` 包。`model` 由应用提供。

```java
record Person(String name, int age) {}

try {
    Person person = model.generate("张三今年 28 岁", Person.class);
    System.out.println(person.name() + " " + person.age());
} catch (UnsupportedCapabilityException e) {
    System.out.println("模型不支持结构化输出");
} catch (OutputParseException e) {
    System.out.println("响应不是完整的 JSON");
} catch (OutputValidationException e) {
    System.out.println("字段不符合要求 " + e.path());
}
```

返回 `{"name":"张三","age":28}` 时输出 `张三 28`。若缺少最后的右括号，进入解析错误分支。若年龄是字符串 `"28"`，校验错误定位到 `$.age`。失败不会重试，也不会自动去除 Markdown 代码围栏。

如需设置单次调用的温度、输出上限、私密标记或取消信号，可使用 `model.generate(request, Person.class)`。原请求保持不变。若显式设置的 `outputSchema` 与生成的 Schema 不一致，调用在发送前结束。

## 流式调用和用量

若需要用量或停止原因，请先显式绑定 Schema，再解析返回的完整响应。`model` 还需要支持 `STREAMING`。此例省略增量展示。

```java
record Person(String name, int age) {}

var output = StructuredOutput.of(Person.class);
var request = ModelRequest.user("张三今年 28 岁").toBuilder()
        .outputSchema(output.schema()).build();
var response = model.stream(request, delta -> {});
Person person = output.parse(response);
var usage = response.usage();
```

`parse(response)` 和快捷调用都要求 `StopReason.STOP`。超长截断、内容过滤或工具请求即使带有看似完整的 JSON 也会抛出 `IllegalStateException`。仅在调用方已经确认文本完整时使用 `output.parse(json)`。同一份 `StructuredOutput` 可跨线程复用，业务构造器应自行保证线程安全。

## 类型与校验规则

- 根类型是有可访问规范构造器的 Java 记录，支持局部记录和嵌套记录。使用命名模块时应让模型库能访问记录的构造器。拒绝循环类型、泛型记录、动态键对象、原始集合、通配符和任意 `Object`。
- 对象按声明顺序生成属性，所有字段必填，拒绝 `null` 和额外属性。列表使用 `List<T>`，结果列表只读。数组支持原始类型和记录元素。字符串、布尔值及枚举名称严格匹配。枚举按 `name()` 解析。
- 整数支持 `byte`、`short`、`int`、`long`、对应包装类型以及 `BigInteger`。只接受整数形式的 JSON 数字，拒绝小数点、指数形式和越界值。`float`、`double` 及对应包装类型拒绝无穷值和非零数下溢到零。精确小数使用 `BigDecimal`。
- 单个 JSON 值必须完整，重复键、尾随输入和超过解析器限制的内容归入 `OutputParseException`。字段错误沿声明定位，如 `$.members[1].age`。未知字段和记录构造器拒绝的值定位到所属对象，避免在错误中显示原始键名、内容或业务异常。
- 类型推导最多展开 4096 个节点、48 层嵌套，JSON 输入最多嵌套 128 层。无法展开的类型会在发送前被拒绝。模型提供方还可能对支持的 Schema 子集另有限制。

在仓库根目录运行 `mvn -f nonchain-parent/pom.xml -pl :nonchain-openai -am clean test`。参见[类型推导](src/test/java/io/github/nondirectional/nonchain/model/StructuredSchemaTest.java)、[解析与字段校验](src/test/java/io/github/nondirectional/nonchain/model/StructuredOutputTest.java)、[请求隔离与终止检查](src/test/java/io/github/nondirectional/nonchain/model/StructuredGenerationTest.java)和[实际 HTTP 与流式报文](../providers/nonchain-openai/src/test/java/io/github/nondirectional/nonchain/openai/StructuredTransportTest.java)。

## 可计量的输入

`ModelCapabilities.Feature.MEASURABLE_INPUT` 表示模型保证 `prepare` 幂等，并且实际调用使用该方法返回的可见消息、工具和输出约束。准备阶段应先合入请求默认值并完成角色及内容规范化。不要在协议编码或发送阶段悄悄追加指令、工具或改写输出上限。无法满足时请省略该能力，仍可进行普通调用。

`RequestTokenEstimator.estimate(model, config, prepared, streaming)` 按实际输入返回非负数，须计入相关协议开销。按准备请求时绑定的 `config` 选择编码，`model` 只用于识别适配器。配置和能力查询应无副作用，实际发送时由适配器保证输入和配置仍与获准快照一致。计量发生在分发之前，模型的响应仍可通过 `usage()` 独立报告实际用量。估算器与模型都可能接收私密输入。参见 [Agent 的预留与停止规则](../nonchain-agent/README.md#每轮检查上下文预算)和 [Jtokkit 适配器](../integrations/nonchain-jtokkit/README.md)。

## 工具参数

`ToolParameters.of(Input.class)` 为工具的输入记录生成 `schema()`，`parse(json)` 返回新的记录实例。缺少参数文本或传入空白文本时按空对象解析，必填字段仍须提供。工具专用的以下规则不改变上文 `StructuredOutput` 的类型限制。

- `Optional<T>` 组件可以省略，显式传入 `null` 也会绑定为 `Optional.empty()`。额外键仍会被拒绝。
- `List<Integer>` 的数组元素声明为 `integer`，只绑定整数形式的 JSON 数字。`List<Double>` 的数组元素声明为 `number`。
- `Set<T>` 接收数组，按首次出现顺序用 Java 的相等性规则去重。列表、集合与映射返回只读容器，Java 数组由每次解析单独创建。
- `Map<String, T>` 对每个值按声明类型校验。`Map<String, Object>` 保留 JSON 原生对象、列表、字符串、布尔值、空值和数字，整数用 `BigInteger`，小数用 `BigDecimal`。数据中的类名只是普通字符串，框架不会据此加载类。

参见[参数绑定测试](src/test/java/io/github/nondirectional/nonchain/model/ToolParametersTest.java)和[在 Agent 中声明工具](../nonchain-agent/README.md#声明工具)。

## 工具输入与结果的 JSON 边界

调用 `ToolArguments.parse(json)` 后，可先通过 `values()` 检查只读参数，再把同一个对象交给 `ToolParameters.bind`。`without` 仅去掉指定的顶层键。`ToolParameters.values(record)` 直接读取实际业务记录，便于宿主在构造器归一化内容后再次校验。只读视图保留字段和集合的迭代顺序，整数用 `BigInteger`，小数用 `BigDecimal`。要区分浮点正负零时用 `ToolParameters.exactValues(record)`。它保留有限的 `Float` 和 `Double`，可供需审批的工具复核业务参数。

`ToolOutput.of(Output.class).format(result)` 原样保留字符串，其他标量和记录输出为 JSON。枚举使用 `name()`，空的 `Optional` 写作 `null`。记录访问器必须可访问，动态映射中的任意宿主对象、非有限数字和超过 128 层的值会被拒绝。对象和数组各占一层，空容器也计入。参见[输出测试](src/test/java/io/github/nondirectional/nonchain/model/ToolOutputTest.java)。
