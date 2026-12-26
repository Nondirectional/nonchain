# P1-05 调研

工作基线为 `5b9f7194`。

- `chain/src/main/java/com/non/chain/OutputFormat.java:3-6` 只列文本和 JSON 对象。`docs/examples/target-api-1.0.md:46-65` 要求按本地记录构造对象并区分失败；`docs/overview/test-migration-1.0.csv` 里没有 P1-05 行。这里采用新行为断言。
- `nonchain-model/src/main/java/io/github/nondirectional/nonchain/model/` 下，`ChatModel.java:15-28` 提供生成和快捷文本，`ModelRequest.java:50-76` 已支持请求复制与结构化能力检查，`ModelResponse.java:39-44` 明确禁止将截断的结果当完整正文。`JsonSchema.java:12-38` 复制并冻结嵌套结构。
- `providers/nonchain-openai/src/main/java/io/github/nondirectional/nonchain/openai/ChatRequestEncoder.java:65-72` 已把输出格式转为严格 Schema，可直接用回环接口验证，无需新的传输入口。
- `examples/model-only/pom.xml:55-64` 通过白名单验证传递依赖。`providers/nonchain-openai/pom.xml` 已使用 Jackson 2.22.1。核对本机同版 `jackson-core` JAR 后，`JsonFactory` 与 `JsonParser` 已提供数值精度、嵌套深度和重复键检查所需能力，无需在模型层增加厂商 SDK 或通用对象映射器。
