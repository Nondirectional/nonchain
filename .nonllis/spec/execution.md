---
applies-to:
  - "chain/src/main/java/com/non/chain/agent/**"
  - "chain/src/main/java/com/non/chain/flow/**"
  - "chain/src/main/java/com/non/chain/trace/**"
---

# 执行结果与状态快照

## 运行结果

- Agent 正常结束或耗尽轮数返回部分结果时，在发出 `AgentEvent.Complete` 前回填 `llm.contextWindow()`。仅在 Trace 分支回填会让未开启录制的应用得到错误的窗口大小。未声明时保留 `-1`。
- Agent 的运行 span 覆盖记忆读写和模型循环。Agent 或 Graph 执行失败时，先标记运行 span，再用 `TraceRuntimeIds.attach` 关联原异常并原样抛出。作用域按栈顺序关闭。只给异常附加 ID 会让未标错的 span 在关闭时被记为成功。

## 图执行

每次运行单独计步，`Graph.Builder.maxSteps(int)` 默认 1000，只接受正数。在下一节点开始前检查上限，避免把恰好在上限结束的图算作失败。超限时报告待执行节点和上限，发出 `NODE_ERROR`、`GRAPH_ERROR`、`GRAPH_END`，不追加未执行的节点。

事件与历史使用 `new State(current)`，节点 Trace 使用 `current.data()`。它们递归复制列表、集合、映射值和数组。键、消息与业务对象保留引用。最终状态仍可修改，直接传递会导致先前事件中的数据随后改变。

```java
// 错误示例，事件会持有仍在使用的状态。
emit(GraphEvent.graphEnd(current, executedNodes));
// 正确示例，事件保存结束时的状态。
emit(GraphEvent.graphEnd(new State(current), executedNodes));
```

## 回归检查

运行 `mvn -pl chain -Dtest='Agent*Test,Graph*Test,State*Test' test`。核对同步和流式调用、Trace 开关、模型及记忆失败、嵌套容器变化、刚好达到步数上限和超限退出。
