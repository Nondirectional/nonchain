# Journal - non (Part 1)

> AI development session journal
> Started: 2026-12-22

---



## Session 1: 梳理 Nonchain 现阶段待办
<!-- nonllis:session 1 -->

**Date**: 2026-12-22
**Task**: 12-22-app-todo
**Branch**: `main`

### Summary

根据当前实现和复现结果整理 TODO.md，列出 6 项高优先级修复、13 项中优先级完善、8 项可选扩展和 5 组已完成能力。

### Decisions

- 逐行复核了文档差异，原有方向全部保留，优先处理首次使用、解析丢失和执行结果不一致等问题。将遥测导出和高层 Agent 模式从已完成项中拆出。
- 本轮只整理待办，无代码和契约变更，无需更新规范。既有 .openidea/.gitignore 未纳入提交。
- 两项只读调研覆盖 LLM 与 RAG/存储。验证线程首次离线运行缺少 Surefire 组件，续用原线程完成 JUnit 和运行时检查，主会话全量构建通过。
- dispatch: worker=1(~3m) reviewer=0

### Git Commits

| Hash | Message |
|------|---------|
| `78311c7` | docs: 按优先级整理 Nonchain 待办与验收条件 |

### Testing

- [OK] mvn -B -ntp verify 通过。JDK 21 下 542 项测试成功，无失败、错误或跳过。
- [OK] JUnitCore 直接运行 17 项相关测试通过。临时样本复现图失败时根 span 仍为 ok、状态浅复制共享嵌套列表、关闭 Trace 时上下文窗口由 8192 变为 -1。
- [OK] javac --release 11 复现两个入门示例的编译问题，临时修正后通过。最小解析样本复现 HTML 段落和 Markdown 列表、引用丢失。
- [OK] Markdown 解析校验通过，覆盖原清单 16 个主题，25 个本地链接和锚点均有效。git diff --check 通过。

### Status

[OK] **Completed**
