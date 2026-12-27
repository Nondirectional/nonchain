# vLLM 兼容请求

使用 `nonchain-openai`，在[兼容端点](openai-compatible-llm.md)的构建器上选择 `.dialect(OpenAIDialect.VLLM)`。端点使用 API 根地址，模型名要和部署提供的名称一致。只在确认本机服务忽略鉴权时才可省略密钥，内置客户端会发送占位凭据。

## 核对三个协议差异

1. `.thinking(true)` 控制 `chat_template_kwargs.enable_thinking`。需要限制思考时再设置正数 `thinkingBudget`，对应 `thinking_token_budget`。
2. 这一模式读取 `reasoning` 字段，正文仍来自消息内容。不要把思考增量拼成用户可见的答案。`topK` 配置只用于 DashScope。
3. 流式调用请求服务返回用量。服务未提供时，`ModelResponse.usage()` 为空。应用按未知处理，避免把未上报解释为零消耗。

## 本地核验

在仓库根目录执行 `mvn -pl :nonchain-openai -am clean test`。查看[请求编码](../../providers/nonchain-openai/src/main/java/io/github/nondirectional/nonchain/openai/ChatRequestEncoder.java)和[流式工具分片测试](../../providers/nonchain-openai/src/test/java/io/github/nondirectional/nonchain/openai/StreamingToolCallsTest.java)。测试使用本机回环服务。接入自有部署时还需单独确认模板、工具调用和结构化输出能力。
