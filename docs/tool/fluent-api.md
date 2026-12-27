# 用 Tool.define 声明工具

直接依赖 `nonchain-agent`。给每个工具一个稳定的名字、一段明确说明、一个输入记录、输出类型和处理器。下面的例子把温度当作由宿主提供的运行资源，模型只能提交城市。

```java
import io.github.nondirectional.nonchain.agent.*;

public final class WeatherTool {
    public record Input(String city) {}
    public record Reading(String city, double celsius) {}

    public static void main(String[] args) {
        var degrees = ResourceKey.of("temperature", Double.class);
        var weather = Tool.define("weather", "查询本次获准的城市气温",
                Input.class, Reading.class,
                (context, input) -> new Reading(input.city(), context.require(degrees)))
                .targets("city", "杭州", "上海");
        var catalog = ToolCatalog.of(weather);
        System.out.println(catalog.schemas().getFirst().name());
    }
}
```

运行后打印 `weather`。这里只建立目录。执行前，宿主把同一个 `degrees` 键用于 `RunRequest.Builder.resource`，把工具传给 `AgentSpec.Builder.tools`，再为运行时提供 `authorization`。新建一个同名的键无法读取该资源。完整的两轮调用见[按城市限定权限](../../nonchain-agent/README.md#让宿主决定哪些工具可以执行)。

`targets` 给出候选集合。每轮发现和执行时还要检查目标及当前权限。写操作可用 `withSideEffects()` 标记外部操作，用 `requiringApproval()` 要求每次单独批准。两者有不同职责，详见[工具权限和回执](run-context-authorization.md)。
