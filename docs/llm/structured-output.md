# 把响应解析为 Java 记录

当模型支持 `STRUCTURED_OUTPUT` 时，可用 `model.generate(prompt, Person.class)` 生成 Schema、请求一次并解析结果。已经持有完整响应时，用 `StructuredOutput.of(Person.class).parse(response)` 先检查停止原因，再校验结构。下面的例子只依赖 `nonchain-model`。

```java
import io.github.nondirectional.nonchain.model.*;

public final class ReadPerson {
    public record Person(String name, int age) {}

    public static void main(String[] args) {
        var output = StructuredOutput.of(Person.class);
        for (String json : new String[] {
                "{\"name\":\"张三\",\"age\":28}",
                "{\"name\":\"张三\",\"age\":\"28\"}",
                "{"}) {
            try {
                var person = output.parse(ModelResponse.text(json));
                System.out.println(person.name() + " " + person.age());
            } catch (OutputValidationException invalid) {
                System.out.println(invalid.path());
            } catch (OutputParseException malformed) {
                System.out.println("JSON 无法解析");
            }
        }
    }
}
```

依次输出 `张三 28`、`$.age` 和 `JSON 无法解析`。所有记录字段必填，字符串 `"28"` 不能代替整数。不要剥掉代码围栏或忽略额外字段后默默接受结果。业务上的年龄范围仍需由应用或记录构造器校验。

真实调用还要处理两种情况。能力不足会在发送前抛出 `UnsupportedCapabilityException`。响应因长度上限等原因停止时，即使现有文本能解析，`parse(response)` 也会抛出 `IllegalStateException`。详细的数字、集合与嵌套限制见[类型与校验规则](../../nonchain-model/README.md#类型与校验规则)。[示例 03](../examples/target-api-1.0.md#03-强类型结构化输出)覆盖从发起调用到处理失败的整个过程。
