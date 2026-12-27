# 用业务状态编排工作流

当业务规则可以决定下一步时，选择 `nonchain-workflow`。`Workflow<S>` 以具体的业务类型表示状态，节点返回下一份状态，路由读取它并选择下个节点。此例无需模型。

```java
import io.github.nondirectional.nonchain.workflow.Workflow;

public final class ReviewFlow {
    record Ticket(int issues, String status) {}

    public static void main(String[] args) {
        var flow = Workflow.<Ticket>builder().startAt("check").maxSteps(2)
                .step("check", ticket -> ticket)
                .route("check", ticket -> ticket.issues() == 0 ? "ready" : "hold")
                .step("ready", ticket -> new Ticket(0, "可发布")).end("ready")
                .step("hold", ticket -> new Ticket(ticket.issues(), "待修复")).end("hold")
                .build();
        var result = flow.run(new Ticket(2, "待检查"));
        result.failure().ifPresentOrElse(
                failure -> System.out.println(failure.node() + " " + failure.code()),
                () -> System.out.println(result.state().status()));
    }
}
```

输出 `待修复`。把步数上限改成 1 后输出 `hold STEP_LIMIT`。引擎在启动下一个节点前检查上限，刚好完成第二步时可以成功。对照[示例 09](../examples/target-api-1.0.md#09-类型安全工作流)查看节点失败、条件分支和独立运行 ID。

## 状态快照和定位

- 记录含有列表或数组时仍可能发生共享修改。按实际类型配置 `snapshot`，复制嵌套可变元素。路由只读取状态，节点专门产生更新。见[快照测试](../../nonchain-workflow/src/test/java/io/github/nondirectional/nonchain/workflow/StateSnapshotTest.java)。
- 出错时先读取 `failure()` 中的节点和分类，再在获准的诊断通道中按运行 ID 定位原因。已成功完成的节点在后续路由失败时仍会保留记录。
- 在节点中运行 Agent 时，应用保存工作流运行 ID、节点步号和 Agent 运行 ID。一个节点名可以在同一流程里出现多次。不要用名称或局部跨度编号单独关联两份 Trace。见[组合追踪](../../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/WorkflowAgentTraceTest.java)。
