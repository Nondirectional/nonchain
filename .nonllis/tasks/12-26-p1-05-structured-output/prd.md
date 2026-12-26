# P1-05 从 Java 记录生成 Schema 并校验模型输出

Tier: large

## Goal

让调用者用 `model.generate(prompt, Person.class)` 安全得到完整的业务记录，并能分别处理模型能力不足、响应无法解析和字段不合规。

## Requirements

- 依照 `docs/overview/refactor-1.0.md:21,132-149`、`docs/examples/target-api-1.0.md:46-65` 和 `docs/overview/module-boundaries-1.0.md:51,67,101`，在 `nonchain-model` 实现结构化输出、可复用的类型描述与失败分类。使用现有 `ModelRequest.outputSchema` 和 `ModelResponse.requireText()`。
- 支持方法内声明的记录、嵌套记录、枚举、布尔、字符串、整数、小数、数组和参数化列表。为每个对象声明必填项并拒绝多余属性。字段不做字符串到数字等隐式转换。错误不携带原文。不能映射的类型应在发送前拒绝。
- 增补 `providers/nonchain-openai` 的本地协议测试，核对实际发出的 Schema。同步父 POM 和 `examples/model-only` 的依赖校验与说明，保留厂商 SDK 与 Agent 隔离。补充使用文档，验收后只勾选 P1-05。
- 不改 0.x、Agent 工具绑定、授权或流式增量协议，不引入任意类反序列化、自动修补、重试或在线服务。迁移清单没有分配到 P1-05 的旧测试。

## Acceptance Criteria

- [x] 原样编译并运行场景 03，合法响应得到姓名张三、年龄 28。通过本地回环验证 Schema、strict 标志和单次请求。无能力、请求取消和不支持的类型均为零发送。
- [x] 缺少右括号、重复键、空响应或多段 JSON 进入解析分支。缺失、不匹配、越界、空值、多余字段及嵌套数组的错误进入字段校验分支，错误路径可用于定位，如 `$.age`。
- [x] 仅解析正常结束的完整响应。保留原请求设置，不泄露原始内容，类型声明可并发复用。
- [x] 独立模型应用、模块边界、三套根构建、严格编译、示例及文档与差异检查通过。

## Plan

1. 35 分钟内实现 Schema 推导、类型约束及模型层单元测试，运行 `mvn -f nonchain-parent/pom.xml -pl :nonchain-model -am clean test`。
2. 40 分钟内接入 JSON 读取和字段验证、ChatModel 快捷方法，运行模型层解析、并发和异常测试。
3. 30 分钟内验证客户端请求、独立消费及示例，运行 `mvn -f nonchain-parent/pom.xml -pl :nonchain-openai -am clean test`、`jdeps` 和 `javac`。
4. 35 分钟内验证全量构建、路线图链接与 `git diff --check`，提交独立评审。
