# P6-01 实施前核对

| 依据 | 既有行为与迁移决定 | 检查 |
| --- | --- | --- |
| `docs/overview/refactor-1.0.md:58,229–232`、`docs/examples/target-api-1.0.md:191–217` | 问题数决定分支，无需模型。初始状态与首步各有快照 | 0、2、负数和上限 1，独立应用只声明 workflow |
| `nonchain-workflow/pom.xml:12–20`、`docs/overview/module-boundaries-1.0.md:23,52,68,110` | 模块只有 POM。生产方向 workflow 到 core，跨模块关联由应用完成 | 检查运行时依赖树及 jdeps，不引入 model、Agent 或 testkit |
| `chain/src/main/java/com/non/chain/flow/Graph.java:45–164,190–204`、`.nonllis/spec/execution.md:14–27` | 旧图先计入成功节点，再执行边。下一步之前检查上限和待执行节点。第 1000 步直接结束仍成功 | 对照节点失败和路由失败的事件顺序，重用同一流程并发运行，检查步数及 ID |
| `chain/src/test/java/com/non/chain/flow/GraphTest.java:13–392`、`chain/src/test/java/com/non/chain/callback/ChainCallbackTest.java:205–240` | 旧版用字符串 State 和两种回调，异常结束直接抛错 | 保留顺序及完成步骤，业务失败从结果定位，独立监听器分别验证 |
| `chain/src/test/java/com/non/chain/flow/StateSnapshotTest.java:25–146` | 可变列表在步骤与运行后继续变动。旧版固定算法复制向量、共享引用、不同数组类型和环 | 在测试中定义业务快照策略。检查数组、集合、别名、多层共享与环，修改监听器副本后核对其他副本 |
| `chain/src/test/java/com/non/chain/flow/GraphTraceTest.java:29–168`、`docs/overview/test-migration-1.0.csv:192–196` | 旧版关闭录制后不返回 ID，原异常携带定位信息。新版关闭录制仍要生成运行 ID，保留根与节点的关联、错误原因和作用域恢复 | 默认元数据，显式授权后验证前后快照，断言错误原样抛出。第 196 行另在 P7-01 引入 Agent |
| `docs/overview/test-migration-1.0.md:35–45,54,58` | 24 项原方法对应 6 个目标测试文件，保留 628 项来源键及三类计数 | 对比旧版和新版 Surefire 报告，逐项记录对应方法 |

保留现有用户的规范索引修改、其他任务及 `.openidea/`。

## 逐项迁移

按 CSV 行号对照原方法。目标方法由本地和隔离的 JDK 21 报告共同核对。

| 行 | 目标测试 | 行为 |
| --- | --- | --- |
| 169 | `WorkflowEventsTest#workflowSubscriptionsReceiveTheWholeRun` | 主动变更。工作流事件从独立订阅接口发出，不再桥接到 ChainCallback |
| 170 | `WorkflowEventsTest#multipleListenersReceiveIndependentSnapshotsInOrder` | 主动变更。工作流事件从独立订阅接口发出，不再桥接到 ChainCallback |
| 179 | `WorkflowExecutionTest#shouldEmitAllEventTypes` | 保留行为。保留事件、条件路由、错误节点、每次独立计步及恰达上限的成功路径 |
| 180 | `WorkflowExecutionTest#shouldWorkWithoutEventCallback` | 保留行为。保留事件、条件路由、错误节点、每次独立计步及恰达上限的成功路径 |
| 181 | `WorkflowExecutionTest#shouldProvideCorrectStateAtEachEvent` | 保留行为。保留事件、条件路由、错误节点、每次独立计步及恰达上限的成功路径 |
| 182 | `WorkflowExecutionTest#shouldHandleConditionalRouting` | 保留行为。保留事件、条件路由、错误节点、每次独立计步及恰达上限的成功路径 |
| 183 | `WorkflowFailureTest#shouldEmitErrorEventsOnNodeFailure` | 主动变更。节点异常从失败结果定位，事件保留原顺序并仅给出分类，原异常交给可信诊断 |
| 184 | `WorkflowFailureTest#shouldEmitErrorEventsOnEdgeRouteFailure` | 主动变更。路由异常保留已完成节点与事件顺序，通过失败结果定位，事件不含异常正文 |
| 185 | `WorkflowFailureTest#failuresReturnTheLocationAfterDeliveringTheErrorSequence` | 主动变更。通过工作流结果定位错误节点和运行 ID，有无监听器均保留失败信息 |
| 186 | `WorkflowFailureTest#noListenerIsNeededForAFailureResult` | 主动变更。通过工作流结果定位错误节点和运行 ID，有无监听器均保留失败信息 |
| 187 | `WorkflowFailureTest#shouldEmitErrorWhenNodeNotFound` | 主动变更。转向不存在的节点时报告待执行节点和运行 ID，保留错误事件 |
| 188 | `StepLimitTest#shouldRejectNonPositiveMaxSteps` | 保留行为。拒绝步数上限 0 与 -3，异常指出参数名和非法值 |
| 189 | `StepLimitTest#shouldStopSelfLoopAtMaxStepsAndEmitErrorSequence` | 主动变更。在下一步前检测超限，保留错误事件及待执行节点，结果中不追加未执行步骤 |
| 190 | `StepLimitTest#shouldCompleteLoopAtExactMaxStepsAndResetPerRun` | 保留行为。恰达上限时正常完成，新运行独立计步 |
| 191 | `StepLimitTest#shouldReportPendingNodeWhenLimitReached` | 主动变更。在下一步前检测超限，保留错误事件及待执行节点，结果中不追加未执行步骤 |
| 192 | `WorkflowTraceTest#graphRunProducesRootAndNodeSpans` | 主动变更。保留节点和根的关联，状态快照仅在明确授权后录制 |
| 193 | `WorkflowFailureTest#onlyTheTrustedDiagnosticReceivesTheOriginalCause` | 主动变更。在失败结果中定位运行和节点，保留诊断因果关系 |
| 194 | `WorkflowTraceTest#errorFromNodeClosesSpanStackAndAllowsSameThreadRerun` | 主动变更。Error 清理作用域后原样抛出，运行标识通过诊断与 Trace 关联，Trace 只保留错误分类 |
| 195 | `WorkflowTraceTest#noTraceWhenStoreNotConfigured` | 主动变更。未启用录制时不写 Trace，仍分配可定位的工作流运行 ID |
| 197 | `StateSnapshotTest#laterMutationsDoNotChangeEventsHistoryOrTrace` | 保留行为。后续修改不污染既有事件、历史或 Trace |
| 198 | `StateSnapshotTest#copiesContainersAndPreservesSharedReferencesWithinEachSnapshot` | 主动变更。由业务快照策略处理共享引用、嵌套容器、数组与环，验证历史隔离而非固定复制算法 |
| 199 | `StateSnapshotTest#arraysCanHoldSnapshotsWithADifferentContainerType` | 主动变更。由业务快照策略处理共享引用、嵌套容器、数组与环，验证历史隔离而非固定复制算法 |
| 200 | `StateSnapshotTest#sharedArrayLevelsAreVisitedOnceAndCyclesArePreserved` | 主动变更。由业务快照策略处理共享引用、嵌套容器、数组与环，验证历史隔离而非固定复制算法 |
| 201 | `StateSnapshotTest#copiesCyclesAndArraysOfConcreteLists` | 主动变更。由业务快照策略处理共享引用、嵌套容器、数组与环，验证历史隔离而非固定复制算法 |

## 实施与验收证据

- 先核对没有入口时执行测试无法编译，再按场景 09 和旧方法验证。初版执行器遇到业务异常直接抛出，六个失败用例均能复现。按当前阶段分类后，节点失败不额外计步，路由失败保留完成节点。未注册和超限只报告待执行目标。
- 历史与事件取样失败的两个用例先出现异常外泄。现在前者保存可用历史并停止，后者仅省略该订阅者的状态。补测发现第二步快照失败仍可能保留第一步的 Trace 输入。现将已录制状态统一清空，保留元数据与实际执行记录，任意脱敏失败也走同一清理路径。
- 四组专项分别通过 6、18、17、23 项，模块及其上游 `clean verify` 共通过 40 项，其中工作流 38 项。并发同一工作流和交错录制权限分别覆盖 40 个和 32 个运行，嵌套调用在失败与未录制时均遮蔽外层上下文。每次调用结束恢复调用者现场。
- 独立评审核对旧 GraphTest 第 131–153、171–194 行及 GraphTraceTest 第 126–137 行，确认旧版对异常正文和定位入口的断言不再适用。修正第 183、184、194 行分类，保留原事件顺序与 Error 抛出语义，复查原异常、运行 ID 和 Trace 的关联。
