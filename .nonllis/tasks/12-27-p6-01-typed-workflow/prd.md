# P6-01 类型安全工作流

Tier: large

## Goal

让只依赖 `nonchain-workflow` 的应用以不可变业务状态运行场景 09，准确记录条件路由、逐步快照和失败位置。

## Requirements

- 按 `docs/overview/refactor-1.0.md:58,229–232`、`docs/examples/target-api-1.0.md:191–217` 和 `docs/overview/module-boundaries-1.0.md:23,52,68,110` 实现 `Workflow<S>`。保留 `nonchain-workflow/pom.xml:12–20` 的单一 core 生产依赖，测试用 JUnit Jupiter。不改 0.x、Agent 或模型，跨模块的第 196 行由 P7-01 验收。
- 对照 `chain/src/main/java/com/non/chain/flow/Graph.java:45–164,190–204` 和 `chain/src/test/java/com/non/chain/flow/GraphTest.java:13–392`。固定配置，运行状态独立，初始状态和每个完成节点入历史，下一节点前判断步数。业务异常从结果定位，保留事件顺序、已完成的工作和运行 ID。
- 对照同一测试目录 `StateSnapshotTest.java:25–146`、`GraphTraceTest.java:29–168` 以及 `chain/src/test/java/com/non/chain/callback/ChainCallbackTest.java:205–240`。支持业务快照、独立订阅和可选 Trace。运行标识独立于录制。默认不录状态，原始异常仅给显式接入的可信诊断。
- 逐项核实 `docs/overview/test-migration-1.0.csv:169–170,179–195,197–201`。补充 README、场景、迁移说明、路线图和适用规范。排除通用对象复制、分布式调度、持久化恢复和真实模型调用。

## Acceptance Criteria

- [x] 输入 0 和 2 分别到 ready、hold，恰好两步完成。负数定位 check，同一运行只结束一次。不可变定义复用及并发执行不串状态、历史、运行 ID 或步数。
- [x] 拒绝非法上限。默认上限 1000。循环、未知目标、节点失败、路由失败和超限的失败码、节点、因果与顺序明确。未执行的节点不入历史，路由失败保留已完成步骤。
- [x] 独立监听器均收到对应事件，已交付的历史、Trace 和其他监听器不受后续修改污染。覆盖嵌套容器、数组、共享引用和环，快照策略失败时不泄露活动状态。
- [x] 录制关闭、元数据、显式状态三条路径可区分。节点关联根运行，嵌套执行、异常及 Error 返回后恢复调用线程现场，异常正文不进入公开诊断和 Trace。覆盖 24 项旧行为。
- [x] 专项、全量、重复测试、编译与模块依赖、独立消费、文档、迁移清单和独立只读评审均通过。

## Plan

从仓库根运行，专项命令 `workflow` 表示 `mvn -o -B -ntp -f nonchain-parent/pom.xml -pl :nonchain-workflow -am -Dsurefire.failIfNoSpecifiedTests=false`。每片先写测试或可独立验证的示例，再核对实现及相关回归。

1. 35 分钟。配置、不可变状态、执行路径、普通事件和场景 09。运行 `workflow -Dtest=WorkflowExecutionTest test`。
2. 35 分钟。节点、路由、缺失目标、失败结果与因果、步数边界。运行 `workflow -Dtest=WorkflowExecutionTest,WorkflowFailureTest,StepLimitTest test`。
3. 40 分钟。多订阅者和业务快照，验证隔离及异常。运行 `workflow -Dtest=WorkflowEventsTest,StateSnapshotTest,WorkflowFailureTest test`。
4. 40 分钟。Trace 关联、录制策略、异常恢复及可重入执行。运行 `workflow -Dtest=WorkflowTraceTest,StateSnapshotTest,WorkflowFailureTest test` 及 `workflow clean verify`。
5. 40 分钟。逐项迁移、示例与说明。运行 `mvn -o -f nonchain-parent/pom.xml clean verify`、根 JDK 11/17/21 `mvn -o clean verify`、`mvn -o -pl chain -Dtest='Agent*Test,Graph*Test,State*Test' test`、`javac --release 21 -Xlint:all -Werror`、`jdeps`、独立 BOM 应用与重复测试、`git diff --check`。独立评审通过后判断规范，变更后复验和独立复审，再本地提交归档。
