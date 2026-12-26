# P4-04 分离真实交互和每轮模型上下文

Tier: large

## Goal

每次运行只加载一份动态资料，多轮模型请求各自组装工作副本。持久化真实交互、运行进度、事件和授权的正文接收器保持独立，资料与通知不进入后续会话。

## Requirements

- 遵循 `docs/overview/refactor-1.0.md:44,153-167,208-227`、`docs/examples/target-api-1.0.md:114-140`。在运行时显式配置可并发的 ContextProvider，根据本次运行的真实宿主身份加载不可变 ContextSnapshot。排队取消、未准入、零调用配额和模型未明示支持私密输入时不加载。失败安全结束且零发送。
- 按轮通过 ContextAssembler 生成 ModelContext。平台指令和 Agent 指令保留可信优先级。参考资料独立按用户角色和 JSON 列表传递，模型伪造的标签、指令和调用不能取得权限。考虑模型的多系统消息能力。历史、当前输入、工具组、Skill、转向和收尾的相对顺序正确。
- 加载宿主动态资料的运行按私密请求处理。原始快照不进入历史、公开事件、诊断和 Trace。按请求授权的输出保持可用。UI 通知不进入准备、持久化或模型可见消息。模型失败不丢失运行 ID，不能通过适配器、回调、公开错误和日志泄露。
- 迁移 17 项，见 `docs/overview/test-migration-1.0.csv` 的 P4-04。在 `examples/integration-tests` 增加本地适配器与 Agent 联合测试，独立于发布库依赖图。更新 Agent 说明、迁移表所需差异和路线图。排除线上服务、0.x 改动、预算估算、压缩、长期记忆及子代理。

## Acceptance Criteria

- [x] 同步、异步、流式和多轮共享一份运行内资料，后续请求刷新，并发同名会话不串用。空值、异常、取消和权限边界有回归。
- [x] 模型工作副本按可信指令、参考资料、历史和当前交互组装。通知和伪造角色不破坏消息与工具配对，资料不写入历史，真实交互完整。
- [x] 本机模拟兼容端点的隐私错误测试通过。诊断、进度、Trace、持久化及外部适配层不直接泄露资料。
- [x] 迁移 17 项、文档示例、严格编译、依赖与消费、隔离根回归、独立评审通过。

## Plan

1. 40 分钟内接入提供器、隐私标记与只加载一次的执行路径，使用 `mvn -o -f nonchain-parent/pom.xml -pl :nonchain-agent -am clean test` 验证。
2. 40 分钟内完成每轮组装和可信角色、Skill 与历史、通知与持久化回归，复跑 Agent、运行和上下文测试。
3. 40 分钟内接入本地兼容服务集成测试，使用 `mvn -o -f nonchain-parent/pom.xml -pl :integration-tests -am clean test` 或对应模块坐标验证。
4. 40 分钟内更新文档和迁移，执行 `mvn -o -f nonchain-parent/pom.xml clean verify`、并发测试、隔离根构建、严格编译、消费和独立评审。
