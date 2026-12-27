# 消息、请求与响应

`nonchain-model` 使用 `Message` 表示模型可以看到的输入。系统和 Agent 指令由受信宿主提供。用户偏好、检索内容和文件文字即使包含指令，也不能因此变成系统消息。只需要界面显示的提示走 `RunRequest.Builder.onNotice`，不要放入对话历史。

## 组装一轮请求

下面的类只构造输入，声明 `nonchain-model` 即可运行。

```java
import io.github.nondirectional.nonchain.model.*;
import java.util.List;

public final class Messages {
    public static void main(String[] args) {
        var request = ModelRequest.builder().messages(List.of(
                Message.system("回答时给出单位。"),
                Message.user("杭州气温是多少？")))
                .temperature(0.0).maxOutputTokens(128).build();
        var next = request.toBuilder().maxOutputTokens(256).build();
        System.out.println(request.maxOutputTokens() + " " + next.maxOutputTokens());
    }
}
```

输出为 `128 256`。单次选项覆盖共享默认值，显式温度零会保留。`ChatModel.prepare` 的默认实现调用 `ModelRequest.resolve`，合并参数并检查模型能力。`AbstractChatModel.prepare` 还会检查取消状态和工具配对。直接实现 `ChatModel` 的适配器需要自行处理这两项检查。

## 读取结果

| 观察到的值 | 应用动作 |
| --- | --- |
| `StopReason.STOP` | 读取完整正文，结构化场景再做[字段校验](structured-output.md) |
| `TOOL_CALLS` | 由获准的执行器处理调用，按原 ID 和顺序配对回执，再进入下一轮 |
| `LENGTH`、`CONTENT_FILTER`、`OTHER` | 保留停止原因，避免把截断内容当成完整结果 |
| `usage().isEmpty()` | 保留未知用量，单独记录缺失情况 |

`ChatModel.stream` 的监听器接收有序的 `ModelDelta`，同一次调用还会返回完整的 `ModelResponse`。展示增量后不要再次拼接完整正文。传输中断时已显示的片段不能作为正式工具调用。涉及多轮工具或写入时还需检查 [Agent 的终态](../../nonchain-agent/README.md#判断运行是否结束)。

相关代码见[模型接口](../../nonchain-model/src/main/java/io/github/nondirectional/nonchain/model/ChatModel.java)和[消息约束](../../nonchain-model/src/main/java/io/github/nondirectional/nonchain/model/Message.java)。
