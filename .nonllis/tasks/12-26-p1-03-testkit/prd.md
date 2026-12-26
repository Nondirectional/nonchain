# P1-03 建立离线模型脚本、假工具和事件断言

Tier: large

## Goal

让后续模块和应用在无网络、无凭据的测试中确定性重放多轮工具调用、流式片段、用量及中途异常。

## Requirements

- 在 `nonchain-testkit` 按 `docs/overview/refactor-1.0.md:19,128` 与 `docs/overview/module-boundaries-1.0.md:60,70` 提供脚本化聊天模型、模拟工具、顺序事件及调用次数断言。
- 承接 `docs/overview/test-migration-1.0.md:13` 所述测试辅助能力，复用公开 `model` 协议。保存不可改写的调用列表和顺序，支持按本次请求动态回复。脚本超用、未用和失败应可识别。
- 在 `ModelRequest` 上封装实时取消检查，`AbstractChatModel` 与脚本模型复用该方法。用 `jdeps` 确认 Testkit 制品仅直接引用 JDK 和模型模块。
- 提供使用说明与测试，验收通过后只勾选 P1-03。不依赖 Agent、厂商或真实服务，不引入运行时测试框架，不向 `core` 或 `model` 反向添加测试依赖。

## Acceptance Criteria

- [x] 可在同步和流式模式重放完整工具对话，检查调用 ID、工具结果、片段顺序、最终文本、已知和未知用量。
- [x] 支持模型异常、流中断、工具异常、取消、脚本耗尽及多余步骤。拒绝不匹配的工具名，错误断言不包含测试内容。
- [x] 并发进入不会复用脚本步骤，用户回调不在脚本锁内运行。返回的历史快照不随后续调用改变。
- [x] 独立和三组根构建、依赖方向、说明、路线图与差异检查通过。

## Plan

1. 30 分钟内建立模型脚本、调用快照与可用量响应，运行 `mvn -f nonchain-parent/pom.xml -pl :nonchain-testkit -am clean test`。
2. 30 分钟内补充假工具、事件断言和完整多轮测试，验证异常、流中断及并发，运行测试模块和重复并发用例。
3. 25 分钟内完成示例、依赖检查与路线图，运行独立 `clean verify`、三套根 `mvn -o -B -ntp clean verify`、链接和 `git diff --check`，提交独立评审。
