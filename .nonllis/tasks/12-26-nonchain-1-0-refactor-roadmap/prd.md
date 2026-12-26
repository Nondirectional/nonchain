# 记录 Nonchain 1.0 重构方案和分阶段 TODO 清单

Tier: trivial

## Goal

把已确认的 Nonchain 1.0 重构方案保存为一份可逐项勾选、长期维护的中文路线图。

## Requirements

- 在 `docs/overview/refactor-1.0.md` 顶部按 P0–P7 列出带编号、可验收的 TODO，正文保留设计理由、目标 API、模块边界和迁移顺序。
- 从根目录 `TODO.md:1-5` 添加入口，保留现有 0.x 清单。现有导航见 `README.md:402-407`，Personal Agent 场景见 `docs/overview/personal-agent.md:1-14`。
- 只保存方案，不实施重构、不变更现有契约或配置，不处理其他任务。

## Acceptance Criteria

- [x] P0–P7 各有独立复选项和可核验的完成条件，初始不勾选任何尚未完成的 1.0 工作，说明逐项更新方式。
- [x] 正文区分现状与目标，涵盖已确认方案及多用户共享 Agent 的验收场景。
- [x] 复核 Markdown、编号、链接、变更范围和空白，确认原有 TODO 内容及勾选状态不变。
