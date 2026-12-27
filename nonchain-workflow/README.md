# 类型安全工作流

`nonchain-workflow` 面向有明确步骤和路由的同步业务流程，运行时只依赖 `nonchain-core`。使用 Java 21，导入 [Nonchain BOM](../nonchain-bom/pom.xml) 后声明 `io.github.nondirectional:nonchain-workflow`。下面的代码放在方法中，各示例独立运行。导入 `io.github.nondirectional.nonchain.workflow.*` 和 `java.util.*`。

## 评审分流

`step` 返回下一份业务状态。`route` 读取这份状态，选择下一个节点。固定终点用 `end`，有条件结束的路由可以直接返回 `Workflow.END`。名称使用固定、非敏感的标识，不能把输入正文当作节点名。

```java
record Review(int openIssues, String status) {}

var flow = Workflow.<Review>builder().name("release").startAt("check").maxSteps(2)
        .step("check", state -> {
            if (state.openIssues() < 0) throw new IllegalArgumentException("问题数为负");
            return state;
        })
        .route("check", state -> state.openIssues() == 0 ? "ready" : "hold")
        .step("ready", state -> new Review(0, "可发布")).end("ready")
        .step("hold", state -> new Review(state.openIssues(), "待修复")).end("hold")
        .build();

for (int count : List.of(0, 2, -1)) {
    var result = flow.run(new Review(count, "待检查"));
    result.failure().ifPresentOrElse(
            failure -> System.out.println(failure.node() + " " + failure.code()),
            () -> System.out.println(result.state().status()));
}
```

依次输出“可发布”“待修复”“check NODE_FAILED”。每次运行分配独立的 `runId()`、执行记录和步数。上限默认为 1000，必须为正数。准备启动下一节点时才检查。两步完成的流程在上限为 2 时成功。将上限设为 1 后，输入 2 得到 `STEP_LIMIT`，`failure.node()` 为 `hold`，实际只执行了 `check`。

- `executedNodes()` 按次序保存返回有效状态的节点，重复经过同一节点会重复记录。`history()` 从初始状态开始，随后每个完成节点增加一条快照。
- 节点抛出异常或返回空值时，结果标记 `NODE_FAILED`。路由抛错或返回空白、空值时标记 `ROUTE_FAILED`，保留刚完成的节点。指向未注册的节点时，`UNKNOWN_NODE` 给出待执行名称。路由只读，不能改动业务状态。
- 失败时依次收到 `NODE_ERROR`、`WORKFLOW_ERROR`、`WORKFLOW_END`。`diagnostics((failure, cause) -> ...)` 仅供可信宿主定位原异常，切勿直接记录私密正文。节点和路由抛出的 `Error` 会在清理后原样抛出。虚拟机故障不保证事件和录制完整。

## 可变状态和订阅

优先使用完全不可变的业务类型。若状态中含有可变列表、数组或共享引用，按业务语义注册 `snapshot`。每次调用须返回独立快照，处理别名、嵌套成员和环。默认直接复用状态。只读的历史列表本身不保护可变元素。调用方仍拥有当前状态和自己的快照。

```java
var events = new ArrayList<WorkflowEvent<List<String>>>();
var flow = Workflow.<List<String>>builder().startAt("append")
        .step("append", list -> { list.add("已检查"); return list; }).end("append")
        .snapshot(ArrayList::new).onEvent(events::add).build();
var result = flow.run(new ArrayList<>(List.of("收到")));
result.state().add("已归档");
System.out.println(result.history().getFirst());
System.out.println(events.getLast().state().orElseThrow());
```

输出为 `[收到]` 和 `[收到, 已检查]`。支持多个 `onEvent`，按注册顺序同步交付，每位订阅者单独取样。事件可能含敏感数据，只接入可信监听器。某次事件无法取样时，`event.state()` 为空。无法生成历史快照时运行以 `SNAPSHOT_FAILED` 结束，保留实际完成的步骤以及此前可用的历史。普通监听器故障不会阻断其他订阅者。并发复用同一流程时，各运行应独占可变输入，共享的函数与监听器须支持并发。

## 可选 Trace

不设置 `traceTo` 时不写记录。默认只记录元数据。只有运行明确允许并且配置了 `redactState` 时才录制节点输入、输出。策略收到独立副本，其输出也会再次取样。取样或脱敏失败时丢弃该运行的全部 Trace 状态内容。事件与返回给调用方的历史仍遵循各自的快照规则。

```java
record Ticket(String subject, int open) {}
var traces = new ArrayList<WorkflowTrace<Ticket>>();
var flow = Workflow.<Ticket>builder().startAt("close")
        .step("close", t -> new Ticket(t.subject(), 0)).end("close")
        .traceTo(traces::add).redactState(t -> new Ticket("已隐藏", t.open())).build();
flow.run(new Ticket("内部标题", 1));
flow.run(new Ticket("内部标题", 1), WorkflowTrace.Recording.ALLOW_STATE);
System.out.println(traces.getFirst().nodes().getFirst().input().isEmpty());
System.out.println(traces.getLast().nodes().getFirst().output().orElseThrow().subject());
```

输出为 `true` 和“已隐藏”。录制开启后，在节点函数或路由中可用 `WorkflowTrace.current()` 读取当前运行 ID 与从 1 开始的节点序号。同步嵌套工作流把调用节点记为 `parent()`。跨线程关联由应用显式传递。录制与诊断回调只负责观察，不能用于决定是否执行业务操作。

参见[执行与路由](src/test/java/io/github/nondirectional/nonchain/workflow/WorkflowExecutionTest.java)、[错误定位](src/test/java/io/github/nondirectional/nonchain/workflow/WorkflowFailureTest.java)、[步数边界](src/test/java/io/github/nondirectional/nonchain/workflow/StepLimitTest.java)、[订阅隔离](src/test/java/io/github/nondirectional/nonchain/workflow/WorkflowEventsTest.java)、[业务快照](src/test/java/io/github/nondirectional/nonchain/workflow/StateSnapshotTest.java)和[录制与嵌套](src/test/java/io/github/nondirectional/nonchain/workflow/WorkflowTraceTest.java)。
