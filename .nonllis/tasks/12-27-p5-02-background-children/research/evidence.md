# P5-02 调研与验收对应关系

基线为 P5-01 工作提交 `5719c03` 与归档 `91137c3`。以下现状描述以该基线为准，新断言列在文末。

## 1.0 现状

- `ChildRuns.java:14–45,76–95` 每个父任务持有一个串行执行器，先返回 ID，父级收尾时逐项交付。缺少按运行配置的并发、超时和显式控制。
- `ChildTask.java:144–192` 用完成信号和原子消费状态区分已提交、已交付。每 50 毫秒检查上级取消，当前没有截止时间。显式获取应复用消费逻辑。
- `RunControl.java:120–159` 既有转向、取消和答案接受的互斥规则。用 `RunEngine.java:146,179–191` 的下一轮消息和结束判断继续推进，避免另写模型循环。
- `ChildTask.java:69–99` 与 `ChildRuns.java:61–69` 当前只检查前台历史回执。显式获取的后台正文进入真实交互后，必须按获取步骤追踪授权。不可将后台启动步骤当成交付步骤。
- `DelegationCatalog.java:13–14` 已保留两个工具名。参照 `ToolDiscovery.java:61–68` 和 `ToolExecutor.java:80–140` 接入。Java 记录的访问器不可命名为 `wait()`，采用 `waitForCompletion`。
- 旧版 `chain/src/main/java/com/non/chain/agent/Agent.java:1676–1679` 并发默认 4，等待 60 秒。1.0 从串行改为可配置，保留已有默认顺序。`BackgroundSubAgentManager.java:309–346,355–404` 的等待与消费分支需覆盖排队超时和轮询未完成时的行为。

## 13 个迁移来源与计划验证

| CSV 行 | 旧断言位置 | 目标测试和要点 |
| --- | --- | --- |
| 20 | AgentAuthorizationBoundaryTest.java:363 | BackgroundQueueTest 核对已完成、在途和未启动三种记录，截止时间和无忙等 |
| 27 | AgentContextDelegationTest.java:185 | BackgroundDeliveryTest 显式等待返回对应失败，不得经后置改写 |
| 28, 29, 33 | AgentContextDelegationTest.java:259,300,566 | ChildCancellationTest 取消后不能启动新工具或把快照带到另一请求，上级信号持续有效 |
| 34 | AgentContextDelegationTest.java:582 | ChildRunBudgetTest 转向计入子任务下一轮预算 |
| 115, 116, 117 | SubAgentAdvancedTest.java:220,235,242 | BackgroundQueueTest 控制工具按允许目标展示，无目标不展示，保留后台参数 |
| 121, 122, 123 | SubAgentSkillTest.java:263,287,325 | ChildProgressTest 回调故障隔离、同名独立 ID、提交与实际执行关联 |
| 138 | SubAgentTest.java:519 | BackgroundDeliveryTest 并行委派乱序完成后按原调用配对 |

## 实际迁移断言

沿用 CSV 原始分类。校验时按来源键对照三套 JDK 的旧版测试报告，并按下表对照独立父工程和根工程 JDK 21 的新报告。

| CSV 行 | 新测试 | 核对内容 |
| --- | --- | --- |
| 20 | `BackgroundQueueTest#oneDeadlinePreservesFinishedWorkStopsTheQueueAndAllowsANewBatch` | 先完成的结果仍可读，在途任务收到停止信号，排队的两次调用都为零，下一批可执行 |
| 20 | `BackgroundQueueTest#aBatchWithNoStartedChildTimesOutAndClosesAdmissionBeforeCallbacks` | 出队后在授权处阻塞，整批无启动事件，排队项在截止时间后收到零步终态并释放阻塞项 |
| 27 | `BackgroundDeliveryTest#anExplicitFailureIsPairedWithTheReadAndCannotBeRewritten` | 显式等待返回子任务失败，获取 ID 和失败消息配对，后置改写次数为零 |
| 27 | `BackgroundDeliveryTest#waitingForAChildOverBudgetRechecksTheReadAndReportsZeroSends` | 子级估算在父级实际进入等待后才报超限，子模型零发送，交付前复核获取权限，失败配对且跳过后置 |
| 28 | `ChildCancellationTest#aBudgetExitDrainsTheHandlerAndTheNextRunLoadsItsOwnSnapshot` | 父预算耗尽时处理器先退出，同一请求对象再次运行时两次资料分别完整且互斥 |
| 29 | `ChildCancellationTest#aStopAtResponseAuthorizationOrInterceptorBlocksNewTools` | 在响应、定义式与注解式工具的具体授权、前置拦截处暂停，父异常退出后均无新工具调用 |
| 33 | `ChildCancellationTest#explicitWaitAndQueuedWorkStopForEitherParentSignal` | 外部信号和句柄各自阻止排队发送，等两个活动工作退出才有父终态 |
| 34 | `ChildRunBudgetTest#steeringCountsBeforeTheNextBackgroundSend` | 转向进入第二次输入估算，子模型只发送一次并报告预算超限 |
| 115, 116, 117 | `BackgroundQueueTest#schemasRequireEligibleTargetsForEachControl` | 无目标、部分授权、完整授权与拒绝委派分别核对工具名，验证后台参数和查询、转向的必填字段 |
| 121, 122, 123 | `ChildProgressTest#repeatedTargetsKeepSeparateProgressEvenWhenTheListenerFails` | 前台与后台每次回调抛错仍完成，复用同一目标和调用 ID，核对不同步骤的提交、启动、终态和子运行 ID |
| 138 | `BackgroundDeliveryTest#reverseCompletionStillPairsParallelDelegationsByPosition` | 前台、后台均让第二个工具先结束，按位置核对父模型第二轮的调用 ID 和正文或启动回执，再检查隐式结果 |

额外覆盖同一结果并发领取、已完成轮询、控制目标快照、前台与跨请求 ID 拒绝、原委派及显式获取在历史选择时的双重授权。父任务只在工具组结束后收集，先等整批，再执行交付回调。超时触发协作停止，宿主处理器仍须返回。控制工具覆盖本条目的授权边界，完整撤权组合留在 P5-03。

## 初审后的补充验证

在只有一个后台任务时，授权回调按传入的取消信号协作退出。原先在工作线程沿用了父任务的信号，30 毫秒超时后仍阻塞到 1 秒的复现保护时限。复核时保留原身份、会话、调用参数和子记录 ID，观察实际工作的停止信号。父级交付仍读父信号。用 `BackgroundQueueTest#aBlockedParentGrantOnTheWorkerObservesTimeoutAndBudgetExit` 检查批次超时、预算退出、零步终态和正常回填。用 `ChildCancellationTest#recheckingAnEarlierReceiptOrInheritedSkillUsesTheReceivingWorkersSignal` 检查先前获取回执与继承 Skill 的授权回调都可退出，已获准的父级内容仍可用。
