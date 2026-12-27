# 第一次对话

先按[安装说明](installation.md)安装库并创建应用 POM。这个示例只依赖 `nonchain-model`。本地模型收到一个问题后返回固定答案，能验证调用链，无需密钥或网络模型服务。

## 写一个可运行的类

在应用目录中创建 `src/main/java/Hello.java`。

```java
import io.github.nondirectional.nonchain.model.*;

public final class Hello {
    public static void main(String[] args) {
        ChatModel model = new AbstractChatModel(
                new ModelConfig("local", ModelCapabilities.unknown())) {
            @Override
            protected ModelResponse doGenerate(ModelRequest request) {
                request.throwIfCancelled();
                String question = request.messages().getLast().text();
                return ModelResponse.text(question.equals("2 加 2 等于几？") ? "4" : "不知道");
            }
        };
        System.out.println(model.chat("2 加 2 等于几？"));
    }
}
```

## 编译并运行

```sh
mvn -q clean compile org.codehaus.mojo:exec-maven-plugin:3.6.3:java -Dexec.mainClass=Hello
```

预期输出 `4`。改写问题后应输出 `不知道`。`AbstractChatModel` 在分发前合并本次请求参数并校验能力。`ModelCapabilities.unknown()` 表示窗口和输出上限未知，这个例子也没有声明流式、图片或工具能力。

## 下一步

- 只需要完整正文时用 `chat`。需要检查停止原因、工具调用和实际用量时，调用 `generate(ModelRequest)` 并读取 `ModelResponse`。服务没有报告用量时保留未知。
- 用真实服务替换本地模型时看[兼容端点](../llm/openai-compatible-llm.md)。仓库里的[示例 01](../examples/target-api-1.0.md#01-最小模型调用)用回环服务同时验证成功和拒绝凭据的路径。
- 模型要主动查天气时，看[天气工具与步骤上限](../examples/target-api-1.0.md#04-单-agent-工具循环)。完整的工具执行循环由 `nonchain-agent` 提供。
