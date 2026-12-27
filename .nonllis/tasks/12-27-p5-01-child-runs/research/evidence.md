# 依据与接入点

- docs/overview/refactor-1.0.md:180-206 和 docs/examples/target-api-1.0.md:167-189 要求前台与后台通过同一引擎执行，子任务按自身模型预算，父任务在提交前收集仍需交付的结果。工具、委派、审批的权限来源都在宿主。
- docs/overview/test-migration-1.0.csv 的 38 项分配到 10 个测试文件。AgentContextDelegationTest.java:33-180 验证显式继承、恢复时刷新、受限 Schema、子模型窗口与后台交付。docs/overview/test-migration-1.0.md:55 要求在真实协议适配器上验证父级超限时第二次准备后不再发送。
- AgentRuntime.java:26-107 创建 Run 和共享引擎。RunEngine.java:77-183 通过相同入口读取会话、推进步骤、检查配额、确认答案与提交。StepExecutor.java:20-58 交付实际已计量的请求，并在模型响应后执行完整调用组。并行工具可以从不同线程委派，不能共享当前上下文指针。
- ToolDiscovery.java、ToolExecutor.java 和 ToolDispatcher.java 分离每轮可见 Schema、原始与绑定后的参数授权及真正的执行。ToolContext 的操作标识不能授予另一条执行路径。RunControl.java:130-190 通过同步边界决定转向与提交先后。RunRecorder.java:32-76 在最终完成前按会话保存 Trace，子任务需要独立运行标识与可验证的父关联。

- SkillCatalog.java 已预留 delegate_to_subagent、get_subagent_result、steer_subagent，沿用这些名字能让冲突校验和本轮工具发现一致。ToolTargets.restrict 能在生成枚举时剔除未授权候选，工具描述也要按相同可见集合生成。Transcript.groupEnd 能确定一组调用及回执的完整边界。
- RunState.additions() 只含真实交互，messages() 还可能含收尾提示，选择历史应使用前者。RunState.modelCalls() 统计已完成的主请求和摘要，发送中断时 usage 未知，子请求在准备时超限产生零调用。RunRecorder 与 RunTrace 已支持独立根和动作属性，可在已有结构增加父子关联而无需存入会话密钥。

- SubAgentSkillTest.java:120-218 的进度事件曾携带任务、调用 ID、名称、正文和子事件对象，子 Skill 也依赖整次调用的角色开关。1.0 需按 Skill 逐项指定用户角色，仅在独立许可的进度通道提供安全的关联和状态，原业务回调继续隔离。SubAgentTraceTest.java:97-128 的单根 Trace 通过逻辑父子关联迁移，各自按归属保存，父动作指向子运行，子根指回同一父运行的实际调用位置。把不再保证原始布局和正文的断言登记为主动变更，继续验证真实交互和调用次序。
- 对照 0.x 的 SubAgentTest.java:309-510，旧的上下文选择器能够引入全新内容甚至重排工具结果。1.0 的 Transcript.java 要求按调用顺序逐条回填。宿主显式选取父级真实上下文时，只允许原消息和原顺序，缺少一条回执就移除整个调用组。动态未受信资料单独选择和计量，不接受历史选择器自行建立新的可信指令。
- AgentContextPrivacyTest.java:38-85 的旧终态事件包含用量和窗口。1.0 的 RunEvent.Terminal 仅公布状态和步骤数。用量、窗口及父子调用次数要从授权的运行结果与各自 Trace 核对。SubAgentTest.java:558-616 的前置拦截改用固定拒绝码，不能将拦截器的私有提示传给模型。

## 交付与复验

- 实际子任务持有独立 RunControl 和 RunState，按父步骤和组内位置建立 ChildLink。RunRequest.child 只复制身份、会话、资源和传输模式，重新绑定取消及专用进度通道。运行时鉴权首先检查原始字段和绑定字段，具体记录再按对应的子运行 ID 复核。子任务对内部工具和 Skill 另取父策略与目标策略的交集。子级模型使用自己的窗口、步数和调用次数，父结果只为发生过调用的子任务汇总用量。子工具结果未知或记录异常也停止父级，检查动作回执的归属、状态与幂等标识。
- 动态资料只继承参考内容。历史选择器在恢复出非空子会话时不运行。父级的系统指令、平台策略、临时提示、UI 通知与用户 Skill 都不在选择器中。按原消息对象和连续位置验证工具组，回执即使内容和 ID 相同也不能跨组拼接。显式开放的用户角色 Skill 仍在每次准备和交付前复查父、子权限。
- 第一次后台退出测试中，父模型最后一个允许的请求返回文本，子模型正在等待取消。原先父级会先等待子模型而未检查下一轮额度。用受控屏障复现超时后，将步数和调用次数的检查移到等待前，先封住队列，再让所有已开始的工作退出。控制线程不持有执行锁等候。运行结束后不能有下一次模型调用。
- 真实 SDK 测试使用回环端点先返回工具调用，确认处理器结果出现在第二个完整准备请求。在同步与流式适配器完成协议编码后的取消检查处设置屏障，父模型下一轮预算超过窗口。子运行真实接收取消后才释放屏障，核对父级尚未发布终态，等待父任务与子工作线程退出，再断言两次准备、一次请求、一次工具处理和观察器零调用。
- 跨模块测试用单独授权的合成内容和本机回环服务。未调用线上模型或外部业务系统。后台队列本项按父运行串行执行，P5-02 接入可配置并发与显式控制，P5-03 覆盖排队、等待及伪造记录的完整组合。

## P5-01 的迁移断言

| CSV 行号 | 目标测试与方法 | 主要核对项 |
| --- | --- | --- |
| 24, 114 | `ChildRunContextTest#onlyExplicitReferencesFollowThisRunWhileTheIndependentSessionResumes` | 同一请求两次委派、重新请求刷新快照、独立归属与版本 |
| 25 | `ChildRunBudgetTest#actualChildWindowAndVisibleParentSchemaControlTheirOwnSends` | 仅授权目标、子级估算一次与零发送、回填真实超限 |
| 26 | `ChildRunBudgetTest#aBackgroundWindowFailureIsAuthorizedAtDeliveryAndMeasuredAgain` | 交付前授权与异常、超限失败屏蔽、父级重新计量 |
| 31, 32 | `DelegationDefinitionTest#rebuildingAChildDuringDispatchCannotChangeItsPublishedToolsOrStartANestedRun` | 并发改建定义仍仅一个子任务、正常工具保留、嵌套均拒绝 |
| 35 | `ChildRunPrivacyTest#childDataIsPrivateBeforeAnyCallbackAndOnlyAuthorizedResultsReachTheParent` | 传输、实际事件和 Trace、来源、窗口与用量 |
| 44 | `ChildRunContextTest#parentAndChildPoliciesBothConstrainToolsWithoutChangingHostBindings` | 原资源和身份引用、伪造参数、父子双向约束 |
| 113, 443, 444, 445, 446 | `DelegationDefinitionTest#rejectsAmbiguousNamesMissingInstructionsAndNestedTargets` | 嵌套、描述、指令、重名和工具冲突 |
| 118, 119, 125 | `ChildSkillTest#childSkillsUseTheirOwnRolesAndPrivateProgressWhileOrdinaryToolsStillRun` | 有无 Skill、两种角色、进度、后续工具及父级成功正文 |
| 120 | `ChildSkillTest#sharingAnActiveUserSkillRequiresOptInAndBothPolicies` | 允许、默认拒绝、父级撤权和子级限制 |
| 124 | `ChildSkillTest#missingOrSystemSkillsCannotBeExportedAndChildNameConflictsFailAtBuildTime` | 拒绝冲突、无效角色和缺失定义 |
| 126, 131 | `DelegationDefinitionTest#modelSeesOnlyAuthorizedNamesAndPublicDescriptions` | 模型可见的授权目标枚举和公开描述 |
| 127, 128, 129, 132 | `ChildRunTest#sharedModelAndOverriddenModelAreRoutedByTheExactTargetAndCallPosition` | 共享与独立模型、指定目标、回执 ID、位置和用量 |
| 130 | `ChildRunTest#childStopsTransferOnlyTheirStatusAndKeepTheParentCallPaired` | 独立步数、配额、取消和故障，结果不可伪造 |
| 133, 134, 135, 136, 137 | `ChildRunContextTest#selectorCanOnlyRetainOriginalInteractionsAndWholeOrderedToolGroups` | 可见历史、定向裁剪、完整或拆散的工具组、后台窗口 |
| 139 | `ChildInterceptorsTest#parentGuardStopsDelegationBeforeSubmission` | 拒绝后无提交、无事件、子模型零调用 |
| 140 | `ChildInterceptorsTest#childGuardsAndTransformationsApplyOnlyToTheChild` | 父子两组拦截器各自的顺序、调用次数和结果 |
| 142 | `ChildProgressTest#theParentWaitsForTheChildAndDeliversOnceWithoutReplayingItsPrivateEvents` | 父子事件分离、暂缓提交、仅一次交付 |
| 143, 144 | `ChildTraceTest#logicalTreeLinksBothDirectionsAcrossStoresWithoutSharingSubscriptionsOrSpanScope` | 父动作关联子根、子工具位置、双向归属、业务回调隔离 |
| 415 | `DelegatedModelCancellationTest#parentLimitStopsASecondPreparedChildInsideBothTransportsBeforeTheSdkSend` | 本地 HTTP 请求数、退出时序与两种传输 |
| 441, 442 | `DelegationDefinitionTest#namesAndDescriptionsAreFrozenWithThePublishedTargets` | 不可变名称与说明、查找和不存在的目标 |

## 交叉场景

- 两个父任务并发共用定义、运行时、模型和会话存储，子工具用屏障等待对方进入。验证原身份、绑定资源、当次偏好、子运行 ID 以及父子两份历史。独立验证未发现目标、缺失和空任务在提交前退出。即使目标只带普通工具，也不能注册伪装为委派入口的名称。
- 让子模型的初始工作副本超限，压缩允许继承的历史。核对摘要模型实际看到原始约束，子模型使用摘要，子会话只增两条交互。子级和父级的总用量都只计算一次。另在父级估算和最终会话提交前撤回已交付记录的权限，验证新请求和提交被阻止。
- 变异检查分别改变权限、身份、工具组匹配、作用域、取消、用量与 Trace 关联。首轮有六个反例仅通过缺值或索引异常中止测试，补齐存在性及状态断言后 41 个变异均由断言明确拒绝。

## 独立评审后的回归

- 初审指出较早前台委派的回执可能通过历史选择再次送入另一子任务。使用相同调用 ID 复现，撤权后第二个模型仍收到一次请求。按父步骤检查较早已交付的前台记录，在选取前后、估算、摘要、实际发送前分别撤权。保留授权时核对完整回执。
- 打开 Trace 复现用户角色 Skill 复核时父回调看见子运行作用域，以及已提交但未启动的第二个任务只有父动作关联。隐藏异属作用域，取消时保存子根并只报告一次零步骤终态。
- 将后台委派与长工具结果放进同组，短摘录曾改写运行 ID。摘录与摘要都保留本次运行的真实后台回执，只有该回执导致超限时不调用摘要或继续发送。
- 复审时用普通工具返回 UUID，复现误保护导致本可摘录的请求提前超限。按父步骤与动作位置核实子记录，只保护当前工作副本中的原始回执对象。对照启用和未启用委派的普通工具，都能按原规则摘录。
- CSV 第 128 行旧断言省略了子模型。1.0 由宿主显式提供相同模型，修正为主动变更。第 129 行独立模型覆盖仍为保留行为。
- 第 124 行的同名冲突从委派时软失败提前到构建时拒绝。第 133、137 行从自动继承改为显式选择，另以 `ChildRunContextTest#parentInteractionsRequireAnExplicitHistorySelectorOnBothPaths` 对照默认行为。第 125 行显式核对无 Skill 时父任务成功与最终正文。第 443 行保留显式空白描述报错，另核实省略描述时使用目标名。
