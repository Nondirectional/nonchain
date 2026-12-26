# P0-01 编写 Nonchain 1.0 十个目标场景的 Java API 示例

Tier: normal

## Goal

从 Java 调用者的角度说明十个目标场景如何使用 Nonchain 1.0，让后续设计可以逐项对照。

## Requirements

- 新增 `docs/examples/target-api-1.0.md`，按 `docs/overview/refactor-1.0.md:94-109` 的 01–10 顺序描述每个场景的最小依赖、宿主输入、Java 21 调用、可观察结果及关键失败行为。
- 遵循路线图的模块与运行边界（`docs/overview/refactor-1.0.md:111-227`），标明这是目标 API，和 0.x 的可运行示例分开。未经验证的候选接口只作示意。
- 验收通过后在 `docs/overview/refactor-1.0.md:5-13` 仅勾选 P0-01，附示例链接，并让十个场景可直接跳转至对应小节。
- 此次只改上述两份文档和本任务记录，不改 Java 实现、POM 或现有示例，不提前执行 P0-02、P0-03 或 P7，不推送。

## Acceptance Criteria

- [x] 十个场景与路线图逐一对应，均有最小依赖、调用片段、预期结果及具体失败或边界情形。
- [x] 示例能区分共享资源和单次运行，明确授权、隔离、预算、审批、工作流错误及检索来源等行为。
- [x] Java 21 语法、Markdown 渲染、链接锚点、进度和差异检查通过。41 项中仅 P0-01 勾选，原有 40 项保持不变。目标 API 的实际运行验证留在实现阶段。
