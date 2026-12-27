# 用注解绑定已有服务

把 `@ToolDef` 放在服务类直接声明的公开实例方法上。方法接收一个输入记录，可选的 `ToolContext` 放在其前或其后。扫描结果按工具名排序。

```java
import io.github.nondirectional.nonchain.agent.*;

public final class Lookup {
    public record Input(String city) {}

    @ToolDef(name = "weather", description = "查询气温",
            targetField = "city", targets = {"杭州", "上海"})
    public String weather(Input input, ToolContext context) {
        return input.city() + " 22 ℃";
    }

    public static void main(String[] args) {
        var catalog = ToolCatalog.scan(new Lookup());
        System.out.println(catalog.schemas().getFirst().name());
    }
}
```

输出 `weather`。温度是合成数据。模型可填写 `city`，宿主提供 `ToolContext`。授权仍由运行时决定，处理器还要按受信身份检查外部资源。`targetField` 和 `targets` 同时使用，目标字段须为必填字符串。

- 返回值应符合声明类型，例如字符串、布尔值、枚举、受支持的数值或记录。不要返回空值。字段的具体约束见[工具参数](../../nonchain-model/README.md#工具参数)。
- 使用 Java 命名模块时，确保 Agent 能访问注解方法，模型模块能访问记录的构造器和访问器。
- 对敏感写操作，可按需要声明 `sideEffects = true` 和 `approvalRequired = true`。见[授权边界](run-context-authorization.md)与[声明方式对照](../../nonchain-agent/README.md#声明工具)。
