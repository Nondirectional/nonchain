# 修复 TODO.md 中六项高优先级问题

## Goal

修复首次对话、文档解析、Agent 和图工作流的六项问题，以测试和示例编译结果验收。

## Requirements

- 修正 README.md:82 与 docs/overview/getting-started.md:104-115 的导入和 ChatResult 访问方式。
- 修复 HtmlDocumentReader.java:61-123 与 MarkdownDocumentReader.java:47-105 丢失段落、嵌套容器、列表和引用正文的问题，保持文档顺序和已有结构化元素。
- 统一 Agent.java:232-269 在 Trace 开关两种情况下返回的上下文窗口，并同步流式完成事件。
- Agent 和 Graph.java:42-63 异常退出时将运行 span 标为 error，保留原异常、runtimeId 和已成功完成的步骤。
- 修复 State.java:17-20 与 docs/graph/workflow.md:58 对快照的约定差异。事件、历史和节点 Trace 隔离常见嵌套容器，可变业务对象的边界写入文档。
- 为 Graph.java:80 增加可配置的节点执行步数上限，异常中注明上限和将执行的节点。
- 更新对应说明并勾选 TODO.md:7-12。其余待办、发布配置和版本号保持原样。

## Acceptance Criteria

- [x] 两处首次对话代码通过 javac --release 11 编译，无需调用真实模型。
- [x] HTML、Markdown 混合样本按顺序保留正文，无丢失或重复，标题、表格或代码块等已有元素不退化。
- [x] 声明窗口 8192 与未知窗口 -1 在同步、流式和 Trace 开关组合下均正确。
- [x] 模型和节点失败时运行 span 为 error，异常实例不变，可由原异常找到 runtimeId。成功路径不受影响。
- [x] 后续节点修改嵌套列表不会改变早先事件、历史和节点输入快照。文档说明支持的容器和自定义对象边界。
- [x] 自循环在上限停止，刚好达到上限并正常退出的图成功，非法配置被拒绝，错误和结束事件顺序可验证。
- [x] 全量 Maven 校验、差异检查与独立评审通过。

## Plan

1. 示例及编译验证（15 分钟）。提取两段示例，以 javac --release 11 编译。
2. HTML 和 Markdown 正文及回归测试（40 分钟）。运行 mvn -B -pl chain-document -am test。
3. Agent 窗口与失败 Trace（30 分钟）。运行 mvn -B -pl chain -Dtest='Agent*Test' test。
4. 图快照、失败 Trace 和步数限制（45 分钟）。运行 mvn -B -pl chain -Dtest='Graph*Test,State*Test' test。
5. 文档、TODO 与集成验收（30 分钟）。运行 mvn -B clean verify 和 git diff --check，交由独立评审核对。
