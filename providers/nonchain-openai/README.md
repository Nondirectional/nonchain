# OpenAI 兼容端点

在 Java 21 应用中导入 [Nonchain BOM](../../nonchain-bom/pom.xml)，声明 `io.github.nondirectional:nonchain-openai`。该适配器传递引入模型协议和 OpenAI Java SDK，使用 Chat Completions、Embeddings 及可选的 `/rerank` 扩展。

## 发起对话

下面的方法体使用 `io.github.nondirectional.nonchain.model` 和 `io.github.nondirectional.nonchain.openai` 两个包。宿主提供 API 根地址 `endpoint`（例如本机服务的 `http://127.0.0.1:8000/v1`）及 `apiKey`。地址应包含版本路径，省略 `/chat/completions`，不允许包含凭据、查询或片段。

```java
try (var model = OpenAICompatibleModel.builder()
        .endpoint(endpoint).apiKey(apiKey).model("qwen-plus")
        .dialect(OpenAIDialect.DASHSCOPE)
        .capabilities(ModelCapabilities.unknown(
                ModelCapabilities.Feature.STREAMING,
                ModelCapabilities.Feature.PRIVATE_CONTEXT))
        .maxOutputTokens(128).build()) {
    var request = ModelRequest.user("2 加 2 等于几？只返回数字。")
            .toBuilder().temperature(0.0).build();
    String answer = model.generate(request).requireText();
    System.out.println(answer);
}
```

服务返回 `4` 时会打印 `4`。需要逐段显示时可用 [流式多模态示例](../../docs/examples/target-api-1.0.md#02-流式多模态对话)。按部署实际能力声明 `IMAGES`、`TOOLS`、`STRUCTURED_OUTPUT` 或 `MULTIPLE_SYSTEM_MESSAGES`。默认能力仅包括流式和私密请求，`capabilities` 会替换整个声明。没有多系统消息能力时，只保留开头的系统消息，后续指令会转为用户消息并避开工具调用和结果之间的位置。

| 模式 | 请求参数 | 思考内容来源 |
| --- | --- | --- |
| `OPENAI`（默认） | 默认不附加思考参数。兼容端点支持时可显式启用 `enable_thinking` 和 `thinking_budget` | `reasoning_content` |
| `DASHSCOPE` | 显式发送 `enable_thinking`，可用 `thinkingBudget` 和 `topK` 设置 `thinking_budget`、`top_k` | `reasoning_content` |
| `VLLM` | 在 `chat_template_kwargs` 中设置 `enable_thinking`，可选 `thinking_token_budget` | `reasoning` |

## 运行边界

- 适配器不从环境变量读取密钥。省略密钥时，内置 SDK 客户端发送占位凭据 `Bearer local`，适用于忽略鉴权的本机服务。内置客户端关闭重定向、请求重发和 SDK 日志，即使环境中设置了 `OPENAI_LOG=debug` 也不记录正文。请配置服务的最终地址。传入 `.client(client)` 时由宿主配置地址、认证、重试、重定向、日志和关闭，不能同时传入地址或密钥。
- 模型可跨请求共享。应用停机、所有调用结束后关闭适配器。请求在编码后、发送前再次检查取消，流式消费也会复核。取消信号无法撤回已发出的请求，阻塞读取仍受客户端超时约束。
- 流式结果以返回的 `ModelResponse` 为准。工具按索引合并，最后的用量分片也会计入，缺失用量保留为空。流中断时可能已显示部分文字，不应执行未完成的工具调用。
- `onRequest`、`onResponse` 是可选的内容观察器。私密请求跳过两者，模型服务和调用方的流式监听器仍会收到相应内容。自定义客户端的日志由宿主控制。`ProviderException` 公开分类和可用的 HTTP 状态码，丢弃 SDK 原始异常与响应正文。业务监听器抛出的异常原样交还调用方。

## 向量和评分

`OpenAICompatibleEmbeddingModel(endpoint, apiKey, model, dimensions)` 的 `embedAll` 接收非空文本批次，按输入索引还原结果。可传 `null` 省略维度。请求指定 `encoding_format=float`，只接受浮点数数组。Base64 响应、缺项、重复或越界索引和维度不一致都会终止整个批次。也可传入已有 SDK 客户端。

`OpenAICompatibleReranker(endpoint, apiKey, model)` 通过 JDK HTTP 客户端访问 `/rerank`。`score(query, documents, topN)` 仅在 `0 < topN < documents.size()` 时发送 `top_n`，无密钥时不发送认证头。结果保留服务端顺序。调用方需对照原候选集核验索引再回配文档。两个适配器均支持 `try` 资源管理。

## 离线验证

在仓库根目录运行 `mvn -f nonchain-parent/pom.xml -pl :nonchain-openai -am clean test`。测试仅访问绑定 `127.0.0.1` 的临时服务，使用合成数据，不验证实际部署的模型能力。可查看[请求与响应](src/test/java/io/github/nondirectional/nonchain/openai/ProviderRequestTest.java)、[交错分片](src/test/java/io/github/nondirectional/nonchain/openai/StreamingToolCallsTest.java)、[客户端与错误](src/test/java/io/github/nondirectional/nonchain/openai/ProviderBoundaryTest.java)、[向量](src/test/java/io/github/nondirectional/nonchain/openai/EmbeddingTransportTest.java)和[评分](src/test/java/io/github/nondirectional/nonchain/openai/RerankTransportTest.java)测试。
