# 连接 OpenAI 兼容端点

导入 [BOM](../overview/installation.md#在应用中导入-bom)，直接声明 `nonchain-openai`。`OpenAICompatibleModel` 使用 Chat Completions 协议。宿主提供服务的 API 根地址、凭据和模型标识。以下类由宿主调用，构建时不会发起请求。

```java
import io.github.nondirectional.nonchain.model.ModelRequest;
import io.github.nondirectional.nonchain.openai.OpenAICompatibleModel;

public final class Ask {
    public static String once(String endpoint, String apiKey, String modelName) {
        try (var model = OpenAICompatibleModel.builder()
                .endpoint(endpoint).apiKey(apiKey).model(modelName).build()) {
            var request = ModelRequest.user("2 加 2 等于几？只返回数字。")
                    .toBuilder().temperature(0.0).maxOutputTokens(32).build();
            return model.generate(request).requireText();
        }
    }
}
```

这段代码适合单次请求。长驻服务应复用模型，等在途调用结束后统一关闭。端点包含部署要求的版本路径，如 `http://127.0.0.1:8000/v1`，省去末尾的 `/chat/completions`。不要在 URL 放入凭据、查询串或片段。已有 SDK 客户端时改用 `.client(client)`，由宿主提供连接设置、日志策略、重试策略和关闭逻辑。

## 接入检查

1. 先在仓库根目录执行 `bash examples/quickstarts/run.sh 01`。本地服务模拟成功与认证失败，不会读取真实模型账户。
2. 按部署核实能力。默认声明流式和私密请求，显式调用 `capabilities` 会替换整套能力。图片、工具和结构化输出分别要求 `IMAGES`、`TOOLS`、`STRUCTURED_OUTPUT`。
3. 服务拒绝时，按 `ProviderException` 的分类和可用的 `httpStatus()` 决定如何响应。认证失败先修正凭据。输出被截断或请求工具时用 `ModelResponse.stopReason()` 分支处理。
4. 处理受限内容时，核对模型服务是否获准接收。私密请求跳过适配器的内容观察器，服务端、获准的增量接收器和自定义客户端仍可能接触原文。

扩展字段见 [DashScope](dashscope-llm.md) 和 [vLLM](vllm.md)。完整错误边界见[适配器说明](../../providers/nonchain-openai/README.md#运行边界)。
