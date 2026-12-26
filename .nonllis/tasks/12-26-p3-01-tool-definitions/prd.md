# P3-01 统一强类型与注解工具定义

Tier: large

## Goal

工具作者可以用 `Tool.define` 或 `@ToolDef` 描述同一个处理器，得到等价的模型参数 Schema 和一致的 Java 绑定，宿主上下文只由运行时注入。

## Requirements

- 按 `docs/overview/refactor-1.0.md:33,192-202` 和 `docs/examples/target-api-1.0.md:67-91` 落地强类型定义、注解绑定、不可变 `ToolCatalog` 和 `AgentSpec.tools`。两种声明共用输入记录、输出类型、参数转换和上下文规则。
- 遵循 `docs/overview/module-boundaries-1.0.md:51,54,67,107`。模型层提供输入 Schema 与值绑定，Agent 保存可执行处理器。复用已有 JSON 和记录类型检查，工具可使用数组、列表、集合、字符串键的映射与可选字段。保持 `StructuredOutput` 的严格记录协议。
- 按 `docs/overview/test-migration-1.0.csv:61-62,453,461-466` 迁移 9 项至 `ToolSchemaTest`。验证宿主注入、标量转换、数组、列表、动态对象、去重与无权限入口。非法签名、重复名称及不支持的类型要在注册时拒绝。
- 更新说明和当前路线图条目。按用户持续授权将旧清单第 461 行登记为主动变更，核对 628 行来源键、分类和汇总。整数列表生成 `integer`，与实际绑定规则一致。只做定义和绑定，授权接入前运行时不公开已注册的 Schema，也不调用处理器。排除 P3-02 的宿主资源与策略、P3-03 的拦截和调度、P3-04 的并行、Skill、子代理、0.x 及厂商适配器改造。

## Acceptance Criteria

- [x] 同一输入记录的两种定义生成相同的 `ToolSchema`，调用得到等价结果，`ToolContext` 不出现在参数、普通诊断和 Schema 中。无宿主上下文无法调用处理器。
- [x] 明确拒绝重复名称、非法签名和不支持的字段，非法参数不触发处理器。标量、嵌套记录、数组、列表、映射、集合和可选字段按声明绑定，支持并发复用。结构化输出仍拒绝动态映射。
- [x] 目录和 `AgentSpec` 保存不可变快照，外部不能通过目录直接执行处理器。公共运行入口保持默认拒绝。9 项迁移和示例验证通过。
- [x] 严格编译、依赖与旧执行路径回归、JDK 11/17/21 根构建、1.0 全量验证和差异检查通过，只勾选 P3-01。

## Plan

1. 40 分钟内扩展模型层的工具参数类型描述和绑定，运行 `mvn -o -f nonchain-parent/pom.xml -pl :nonchain-model -am clean test`。
2. 40 分钟内增加 Agent 工具定义、注解绑定和上下文，运行 `mvn -o -f nonchain-parent/pom.xml -pl :nonchain-agent -am clean test`。
3. 35 分钟内接入目录和定义快照，补签名、隔离和迁移用例，重复运行 `ToolSchemaTest` 和 `ToolParametersTest`。
4. 40 分钟内编译说明示例，核验迁移、依赖、严格编译、独立与根构建及文档，交独立评审。
