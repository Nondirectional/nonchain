# P5-03 授权复核调研

基线为 P5-02 工作提交 `ab0696e` 和归档提交 `9bfcce2`。工作日志 Session 31 指向本任务。前两节记录实施前的核对结果。实际断言及分类见末节。

## 现有检查与待证边界

- `ToolDiscovery.java:61–76` 在获准委派目标中按获取和转向分别过滤。`ToolExecutor.java:89–152` 按本轮目标集合匹配可信记录，校验参数和回调后权限。`ChildInterceptorsTest.java:48–68` 和 `BackgroundDeliveryTest.java:231–256` 已规定隐藏与未知对象的返回码，需和旧版断言对照。
- `ChildRuns.java:26–50` 先复核再登记，通知之后再检查。`BackgroundQueue.java:29–90` 在同一同步边界准入和释放。`ChildTask.java:98–167` 在执行前检查原始调用与具体记录。需让首个后台任务确实占住名额，第二条记录已登记后撤权再放行，避免只测到提交回调。
- `ChildTask.java:198–256` 在控制前和等待后检查授权，`deliver` 先占用消费状态再作发布检查。需区分获取前拒绝和取得结果后的撤权，验证并行读者、仅撤销获取与原委派被撤销时的后续行为。`BackgroundDeliveryTest.java:258–334` 已覆盖部分等待及后置撤权与历史继承场景。
- `ToolDispatcher.java:93–115` 在实际工具调用返回拒绝时发事件。`ChildRuns.java:92–100` 将隐式结果直接交给 `RunState.join`，当前没有对应的隐式拒绝通知。`RunEvent.java:84–90` 已有可按步骤和位置关联的安全事件。
- `RunEngine.java:137–150,178–210` 仅在有下一轮额度时收集。`RequestPlanner.java:92–145` 在请求准备和分发时复核。`.nonllis/spec/nonchain-1.0.md:98–112,188–202` 和 `.nonllis/spec/agent-run-context.md:13–24` 分别给出 1.0 约束及旧版迁移参考。

## 旧断言与计划验证

`docs/overview/test-migration-1.0.csv` 中 P5-03 共 21 项，实施前为 11 项保留行为、10 项主动变更。所有行的计划目标均为 `DelegationAuthorizationTest.java`。行号按含表头的 CSV 计算。旧类位于 `chain/src/test/java/com/non/chain/agent`，最后一组位于同级 `tool`。

| CSV 行 | 旧测试位置 | 计划验证 |
| --- | --- | --- |
| 16 | AgentAuthorizationBoundaryTest:94 | 获取只允许 A，转向整体隐藏。B 的记录无法获取，伪造转向不可用，A 仍能正常领取。记录旧版对隐藏记录的拒绝码差异 |
| 17 | AgentAuthorizationBoundaryTest:156 | 排队期间撤权，保留提交事实，无启动和成功，子模型、子工具均零调用 |
| 18 | AgentAuthorizationBoundaryTest:228 | 前置拦截期间撤销前台委派和转向权限，检查动作、事件、实际输入及拒绝码 |
| 19 | AgentAuthorizationBoundaryTest:308 | 真实等待后撤权，显式和隐式路径的模型消息、Trace 和诊断均无私密正文 |
| 21, 22 | AgentAuthorizationBoundaryTest:433,507 | 普通及收尾轮次按原始调用 ID、任务参数、目标和记录命中策略，拒绝仅交付一次，核对公开事件和旧提示差异 |
| 30 | AgentContextDelegationTest:391 | 显式领取第一条期间让第二条超预算完成，第二条保留至随后的隐式交付，零发送、无丢失或重复。记录旧版两次非阻塞收集与 1.0 交付时点差异 |
| 41, 42 | AgentDelegationAuthorizationTest:46,104 | 授权枚举过滤、隐藏或未知目标拒绝、后台提交前撤权。单一委派入口取代旧布局 |
| 43 | AgentDelegationAuthorizationTest:160 | 同会话不同用户或父运行不能获取、转向他人记录，自己的记录也受当前权限约束 |
| 47, 48 | AgentDelegationAuthorizationTest:383,420 | 按实际工具名和目标发现，只允许一个目标的纯策略可用，不询问无目标容器。对照隐藏和未知目标的旧拒绝码 |
| 49, 50 | AgentDelegationAuthorizationTest:459,488 | 工具开始回调后撤权无子记录，已提交通知后撤权保留零步骤终态及安全拒绝 |
| 141 | SubAgentTest:622 | 普通工具路径不能直接执行子任务 |
| 447, 448, 449, 450 | SubAgentToolRegistryTest:104,130,148,156 | 只暴露获准的目标、任务、后台参数，无目标不暴露，普通工具目录不混入委派 |
| 451, 452 | SubAgentToolRegistryTest:169,182 | 直接使用目标名和委派入口均不能经普通工具目录执行 |

## 实施与逐项验收

先用授权回调、开始事件和真实排队复现了三处差距。模型返回时委派候选已撤销，旧实现仍会调用尝试监听器。排队后拒绝隐式交付时没有公开拒绝事件。获取策略返回前撤销原委派时，后置处理后的正文仍以成功回执出现。修复后，在每次准备回调之间检查候选，控制授权返回后再次检查原委派，隐式交付被拒绝时仅报告一次原位置。真实等待测试在工具或步骤事件之后观察父线程进入限时等待才放行子任务。

初审发现反向撤权问题。若复核原委派时仅撤销本次控制权限，先前的控制许可可能越过领取、转向写入和会话提交。三个回归用例在修复前分别观察到提前领取、消息仍进入子模型、父运行仍提交。现在两份权限按相同顺序复核，具体控制权限最后确认。第 450 行追加普通工具与委派共存时的目录断言。

补齐第 448 行的多目标顺序断言后，重复集成测试在第五轮观察到父任务因预算停止，回环服务却收到第二个请求。`ChildCancellationTest#aBlockedHostSignalMustObserveParentShutdownBeforeTheIndividualCancel` 通过持有子控制锁，隔开整批停止标记与单项取消。宿主信号查询阻塞期间，整批停止已经生效。仅在查询前检查会让这次读取仍返回未取消。修复后查询返回时再读整批停止状态，断言模拟发送为零，并用原双传输测试核对实际请求数。

四组专项按 PRD 顺序分别通过 36、32、31、31 项，组间有重叠。后台、子运行、委派及工具授权合跑通过 91 项，集成及上游通过 541 项。以下 21 个来源键保持原序，其中 4 项保留行为，17 项主动变更。第 16、18、19、21、22、30、48 行调整分类。旧版前缀和提示、拒绝码或收集时点在 1.0 已变更。

| CSV 行 | 新断言 | 覆盖内容 |
| --- | --- | --- |
| 16, 448 | `DelegationAuthorizationTest#eachControlUsesItsOwnTargetSnapshotAndDoesNotConsumeOtherRecords` | 模型收到的两个委派目标按注册顺序排列。新增授权不能追溯放行未发现的转向和获取目标。隐藏记录按未找到处理，仍保留其他结果 |
| 17 | `DelegationAuthorizationTest#revokedWhileQueuedSkipsTheChildAndReportsTheOriginalPositionOnce` | 首项占满队列，第二项保留 ID、零步终态和 Trace，无子模型或工具调用。隐式拒绝精确关联第二项 |
| 18 | `DelegationAuthorizationTest#revokingForegroundAndSteerInsideGuardsPreventsBothActions` | 两次并行拒绝均无启动，子模型下一轮无转向内容。公开码去掉旧前缀 |
| 19 | `DelegationAuthorizationTest#losingTheOriginalGrantDuringAReadBlocksBothPathsAndKeepsDiagnosticsPrivate` | 子任务在实际等待期间完成。拒绝或策略异常后只回填公开码，检查两种传输、会话、父子 Trace 与诊断 |
| 19 | `DelegationAuthorizationTest#refusingOnlyTheWaitingReadLeavesTheSameRecordForAnotherReader` | 仅拒绝一次获取，第二次仍能成功，第三次无法重复消费 |
| 19 | `DelegationAuthorizationTest#withdrawalDuringControlAuthorizationStopsPublicationOfTheTransformedAnswer` | 获取授权检查过程中撤销原委派，后置处理过的结果不得交付 |
| 18, 43 | `DelegationAuthorizationTest#losingSteerDuringTheDelegationRecheckPreventsWritingTheMessage` | 阻塞原委派复核，只撤销转向。子任务无新增消息，仍可获取原结果 |
| 19, 43 | `DelegationAuthorizationTest#losingReadDuringTheDelegationRecheckPreservesTheNextReadersClaim` | 等待结束后在原委派复核期间撤销获取，另一读者保留领取权 |
| 21, 22 | `DelegationAuthorizationTest#normalAndGraceJoinsCheckBothTheSubmittedAndBoundArgumentsOfTheOriginalRecord` | 通过字段顺序区分两份参数，精确匹配原调用和记录。普通与收尾轮次均只注入一次固定码。仅在有下一轮额度时收集 |
| 30 | `DelegationAuthorizationTest#simultaneousCompletionDuringAnotherReadSurvivesUntilItsOwnJoin` | 第一条显式授权期间第二条超限，模型零发送，下一次收集仅交付第二条失败。替代旧版两次非阻塞收集 |
| 41, 42, 47, 48, 447, 448 | `DelegationAuthorizationTest#onlyThePublishedToolAndConcreteTargetAreRequired` | 仅询问公开工具名与候选，单个目标获准可用，描述和枚举经过筛选。隐藏和未知目标都拒绝，统一委派入口支持后台参数 |
| 41, 49, 50 | `DelegationAuthorizationTest#revocationBeforeAndAfterRegistrationHasDistinctProgress` | 分别在模型返回、尝试、拦截、开始和登记后撤权，核对提交、启动、终态和零调用 |
| 43 | `DelegationAuthorizationTest#onlyTheOwningParentCanControlAnActiveBackgroundRecord` | 同会话跨用户、同用户跨父运行及伪造 ID 均不可控制。归属正确的父运行仍可取得结果 |
| 17, 43 | `DelegationAuthorizationTest#childStartListenersCanStillPreventTheActualModelOrToolCall` | 具体子记录在开始事件内撤权时阻止尚未发送的请求和工具处理器执行 |
| 19, 43 | `DelegationAuthorizationTest#anExplicitReceiptRequiresBothGrantsAtDispatchAndCommit` | 获取后在计量、发送或提交时撤销任一权限，阻止后续使用和会话写入 |
| 141, 449, 450, 451, 452 | `DelegationAuthorizationTest#ordinaryCatalogsAndHandWrittenLoopsCannotExecuteDelegation` | 无委派时不暴露入口，普通工具仍可见，直接用目标名、委派和控制入口均不能绕过父运行 |

另由 `BackgroundDeliveryTest` 核对前台记录不可获取、并发领取、后置撤权和已获取内容的历史继承。由 `ChildRunContextTest` 和 `ChildRunBudgetTest` 核对摘要与计量边界。授权回调应可并发、无业务副作用。各次检查不能保证与外部服务的实际受理原子化，已经执行的操作仍须按回执核实。
