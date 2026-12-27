# Nonchain 1.0 测试迁移清单

[逐方法清单（CSV）](test-migration-1.0.csv) 覆盖 0.x 基线 `22c377b` 的 **74 个测试类、628 个测试方法**。按“路线图条目”筛选当前工作，按“目标测试文件”合并重复场景。每一行只计一次，多个旧用例可以落在同一个新测试文件中。

| 来源模块 | 测试类 | 保留行为 | 主动变更 | 淘汰旧入口 | 方法总数 |
| --- | ---: | ---: | ---: | ---: | ---: |
| `chain` | 52 | 290 | 193 | 10 | 493 |
| `chain-document` | 18 | 99 | 2 | 0 | 101 |
| `chain-mysql` | 2 | 9 | 8 | 0 | 17 |
| `chain-postgres` | 2 | 9 | 8 | 0 | 17 |
| **合计** | **74** | **407** | **211** | **10** | **628** |

P2-04 在 CSV 第 101、475–477 行提到的元数据指已经启用 Trace、未授权录制正文时的记录。`AgentRuntime` 默认使用 `Telemetry.off()`，此时仍能取得运行 ID。受信诊断可能收到原始异常，须与公开事件和 Trace 分开处理。参见[运行事件与 Trace 权限](../../nonchain-agent/README.md#观察进度与记录-trace)。

P3-01 将 `ToolRegistryTest.annotationListGeneratesArrayItemsNumber` 归为主动变更。旧版为 `List<Integer>` 生成的 `number` 允许小数，1.0 改用 `integer`，与实际绑定一致。`List<Double>` 的元素类型仍为 `number`。

P3-05 将 `AgentSkillTest.skillActivated_eventFired` 和 `ToolAuthorizationTest.skillDenialInjectsNothingAndEmitsOnlyToolDenied` 归为主动变更。激活事件通过步骤和位置关联原调用，不再向进度订阅者公开 Skill 名称及正文长度。拒绝回执只发送固定公开码，去掉旧前缀和文字提示。宿主注册时的命名冲突仍抛出 `IllegalStateException` 并指出冲突名称。

P4-01 将 `InMemoryChatMemoryStoreTest.testReturnedMessagesAreCopies` 和 `MessageWindowChatMemoryTest.testMessagesReturnedIsCopy` 归为主动变更。1.0 返回不可变快照。需要编辑时先复制列表，修改副本不会改变存储。

P4-02 将 `MessageSerializerTest` 中直接读取无版本用户消息、带工具的助手消息和工具回执的三项断言归为主动变更。新格式要求显式版本，拒绝猜测旧记录的可见性。角色、URL 图片引用、工具配对和原始参数仍可往返。

P4-04 将 `AgentContextProviderTest.referenceRolesAreStructuralAndAuthorizationStillRejectsTheSimulatedCall` 归为主动变更。1.0 的 `RunRequest` 只接收用户输入。原来由调用者传入的两条系统消息改由受信的平台与 Agent 提供。两处模型能力声明都支持多系统消息时分别传入，否则按平台在先的顺序合并。用户可编辑资料仍只通过用户角色的 JSON 列表传递，伪造的角色和指令不能授予工具权限。

P4-05 将 `AgentContextPrivacyTest.neutralizesProviderEstimatorModelAndParallelInterceptorDiagnostics`、`AgentTokenBudgetTest.permitsExactInputLimitAndKeepsBudgetOnlyContentEvents` 与 `AbstractOpenAILLMAgentRequestTest.appliesCapToBothTransportsAndSuppressesBothCallbacksForOnlyPrivateCalls` 归为主动变更。1.0 将拦截器故障隔离到本次工具调用，文本与思考增量通过授权的独立接收器交付，公开事件不含正文。共享模型配置在创建时就拒绝非法默认上限。私密观察限制、刚好达限与两条传输路径的单次预留仍逐项验证。

P5-01 将 CSV 第 35、118、119、124、128、133–137、139、142–144 行的十四个用例归为主动变更。子工具与 Skill 重名时在构建阶段拒绝。前台和后台都要显式选择父历史，默认不传。每个 AgentSpec 都要声明模型。要共享父模型时，宿主把同一实例交给父子定义。父进度只公开外层动作位置，子进度单独订阅，正文与思考增量仍只进入获准的输出通道。用量和窗口在运行结果与 Trace 中核对。父子运行各自保存 Trace，通过运行 ID、父步骤及动作位置关联。Skill 分别配置角色。历史选择器仅可选取真实交互，原调用和回执按顺序保留或整组移除。拒绝委派时只回填公开码。

P5-02 覆盖 CSV 第 20、27–29、33–34、115–117、121–123、138 行。第 27、115–117 行保留主动变更分类。显式等待的失败与获取调用配对，统一入口按工具和目标授权，通过委派的 `background` 参数选择后台执行。其余九项保留行为，覆盖排队超时、取消信号、跨请求资料隔离、转向预算、进度关联及乱序完成后的交付顺序。1.0 默认每个父运行同时执行一个后台任务，显式等待超时后仍能领取，父级收集超时则停止本批剩余工作。

P5-03 核对了 21 项委派授权用例。第 17、43、49、50 行保留行为，包括排队撤权、记录归属和登记前后的进度差异。第 16、18、19、21、22、30、48 行改为主动变更，连同原有的 10 项共 17 项。1.0 对隐藏和未知的委派目标统一返回 `TOOL_TARGET_NOT_ALLOWED`，对无法访问的后台记录统一返回 `TOOL_TARGET_NOT_FOUND`。拒绝回执只含公开码，省去旧前缀和提示。父任务有下一轮额度才收集结果，隐式拒绝事件关联原步骤和位置。第 30 行用显式获取和后续整批收集验证交付顺序，第二条结果以 `BUDGET_EXCEEDED` 交付一次。

P6-01 将 CSV 第 183、184、194 行归为主动变更。节点和路由异常随失败结果返回。保留事件顺序，路由失败仍记录已完成节点。`Error` 原样抛出。宿主通过可信诊断把原异常与运行 ID 关联，Trace 只记错误分类。公开事件不含异常正文。

P6-02 核对 104 项文档用例。第 580 行保留主动变更分类。响应夹带说明或 Markdown 围栏时，应用拒绝整个响应，最多重试两次，再回退到原文切分。其余 103 项保留原有断言，另用[七份原件](../../nonchain-document/src/test/java/io/github/nondirectional/nonchain/document/DocumentSamplesTest.java)验证来源、定位和按页识别。

P6-04 将 CSV 第 202、213、263、274、276、288、319 行归为主动变更。默认窗口仍只取中心，引用必须绑定范围和版本。诊断使用明确的统计快照，不保留后端分析器等可空字段。不可变列表中的 null 元素与缺失的融合策略统一抛出 `NullPointerException`。

P6-04 核对 76 项检索用例。两路召回限制、候选数量、最终条数分开配置。Java 客户端先按完整引用融合，再按原批次下标重排，最后截断。评分响应的下标 2 和 0 分别映射回 c3 和 c1。业务诊断和遥测各自显式启用，只交付统计与固定名称。邻居读取限定在原始授权范围和文档版本。

P6-05 核对 57 项模式选择、列表快照与字段表达式用例。查询条件只能缩小宿主授权，片段 ID 绑定版本和位置。[真实 Elasticsearch 验证](../../integrations/nonchain-elasticsearch/README.md#实例验证)另覆盖并发条件写、三种检索、排名前过滤、同名跨租户与跨库隔离和空命中。

P6-07 将 CSV 第 602、606、608、619、623、625 行归为主动变更。系统消息不能混入会话，错误使用可公开的分类。Trace 按同一会话内的运行 ID 隔离，工作流节点由应用关联。

P6-07 核对 34 项数据库用例。两个数据库分别运行[同一套会话和 Trace 契约](../../integrations/nonchain-jdbc/README.md#验证)。覆盖完整归属、版本追加、清空、幂等、跨连接回放、提交回执丢失和竞争写入。

P7-01 保留第 196、479、480 行的三项行为。[组合用例](../../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/WorkflowAgentTraceTest.java)用真实 Agent 和委派工具验证节点归属与 JSON 往返。[应用层导出](../../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/ApplicationTrace.java)按工作流运行 ID 与步号定位节点，用运行 ID 限定局部跨度编号。只导出树的结构。另测同名节点的并发重复执行和关闭工作流录制。

P7-02 按第 23、45、46 行核对[三个原方法](../../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/PersonalAgentIsolationTest.java)。第 23 行的匿名调用改为第三个已认证用户，进度只含元数据。另两项保留同名会话、子工具追踪和并发屏障，增加不同租户和 Agent 下的回查。[综合验收](../../examples/integration-tests/README.md)在三种数据库上复用同一组测试。

`chain-example` 和 `chain-elasticsearch` 在这个基线没有执行的测试方法。`AdvancedFakeLlm`、`FakeRunLlm` 和 `TestText` 属于测试辅助代码，其中可复用的模型脚本由 P1-03 的 Testkit 承接。

P7-03 移除六个旧模块的 295 个版本库文件。移除前已在 `22c377b` 的隔离副本上分别用 JDK 11、17、21 运行测试，三组报告的 628 个来源均与 CSV 一致。需要查看原方法时，在该提交按来源模块、测试类和方法名查找，例如 `git grep -n testDeserializeLegacyJsonDefaultsToLlmVisible 22c377b -- chain/src/test`。

P7-04 的[旧消息导入测试](../../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/LegacyDataMigrationTest.java)保留第 383 行原方法名和原始输入。缺失可见性标记时，只有宿主独立核实来源、目标和每条内容才允许导入。误配、撤除或替换任何一条都会拒绝整批。[迁移指南](../migrations/upgrade-1.0.md#验证旧消息导入)给出执行命令和支持范围。

## 如何处理一行

- **保留行为**　新入口要重现旧方法验证的外部结果。例如 `AgentAuthorizationBoundaryTest.queuedSpawnRevokedBeforeWorkerStartsRunsNoChildLlmOrTool` 要在子任务启动前撤权，断言模型和工具均未执行。新入口名称可以改变。
- **主动变更**　旧断言与 1.0 目标冲突，按末列的规则改写。若同一方法还验证有效行为，迁移时一并保留。例如关闭 Trace 时仍不写跟踪记录，但运行 ID 必须存在。超出步数时要返回真实终态，已有正文不能代表成功。
- **淘汰旧入口**　仅依赖已移除签名、别名或默认值的断言不再单独迁移。10 项包括旧消息重载 1 项、回调配置 2 项、枚举名称 5 项、`topK` 别名 1 项和默认会话名 1 项。检索模式和融合效果仍有行为测试。

“来源模块、原测试类、原方法”共同确定旧用例。要在旧目录删除后查看原文，可从仓库根目录运行下列命令。

```sh
git show 22c377b:chain/src/test/java/com/non/chain/agent/AgentTraceTest.java
```

618 项保留或变更用例对应的 101 个计划测试文件均已落地并运行。目标路径相对仓库根目录。多个旧方法可以由同一新测试验证，因此不能直接用执行次数代替迁移项数。后续更名或拆分测试时同步修正路径，保留来源键。验收进度见[重构路线图](refactor-1.0.md#todo-list)。

## 按行为检查迁移结果

| 重点 | 需要验证的边界 |
| --- | --- |
| 模型与适配器 | 消息与增量的语义放在 `model`。SDK 转换、系统角色规范化、工具分片合并和发送前取消放在 `openai`。`model` 的自身测试不反向引入 `testkit`。 |
| 执行与授权 | 同步和流式应有相同的终态、用量与停止原因。工具、Skill、委派、控制和交付分别覆盖撤权、伪造目标、拒绝不可改写与零副作用。 |
| 上下文与隐私 | 窗口恰好用尽时可发送，超限时不得发送或重放工具。通知独立于模型上下文。按运行检查隔离、脱敏、录制开关和回调可见性。 |
| 工作流 | 验证条件路由、快照隔离、节点和运行 ID、每次独立计步。业务状态和[快照策略](../../nonchain-workflow/README.md#可变状态和订阅)取代旧的字符串键与固定容器复制算法。参见[录制与嵌套测试](../../nonchain-workflow/src/test/java/io/github/nondirectional/nonchain/workflow/WorkflowTraceTest.java)。 |
| 文档与检索 | 解析、清洗和基础切分留在 `document`。模型驱动的切分放在应用组合测试。区分召回窗口、融合候选数和最终返回数，检查重排、授权范围和引用。 |
| JDBC | 旧的两个数据库模块均用 H2 测试。P6-07 必须在真实 MySQL 和 PostgreSQL 上分别运行共享的会话和 Trace 契约测试，核对建表、版本冲突、消息顺序和幂等。 |

跨模块断言放在 `examples/integration-tests`，使生产模块保持[依赖图](module-boundaries-1.0.md#仓库内依赖图)的方向。每行列出的文件承担该方法的主要验收责任，配套单元测试可早于集成测试落地。

- P1-04 的 `ProviderRequestTest` 在同步与流式发送前检查取消。P4 的 `ProviderPrivacyTest` 组合 Agent 与真实协议适配器，在本地模拟端点验证单次参数、两路内容回调、Trace 和安全失败终态。
- P5-01 的 `DelegatedModelCancellationTest` 让子模型首轮带授权资料发送，第二轮准备好后让父任务超限。等工作线程退出再检查两次准备、一次发送。
- P1-04 的 `RerankTransportTest` 验证评分协议。P6-04 的 `RerankMappingTest` 根据返回索引把分数映射回原候选，验证片段顺序、分数和来源元数据。

## 基线之外还要补什么

旧方法的迁移无法覆盖全部新要求。按[十个目标示例](../examples/target-api-1.0.md)和[最终验收场景](refactor-1.0.md#最终验收场景)补充以下检查。

- P1 验证 BOM 选用、纯模型应用的依赖隔离、请求参数并发隔离以及结构化输出的解析与校验错误。
- P2–P5 验证首个事件、唯一终态、资源所有权、会话提交冲突、跨租户记忆隔离、连续两次压缩、审批恢复和重复批准。P5-04 的[审批授权](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ApprovalAuthorizationTest.java)与[委派发信](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/DelegatedApprovalTest.java)同时覆盖原参数、实际绑定值和草稿权限变化。
- P6–P7 验证同版本重复入库、重排序后第 4 名进入前 3 名、跨知识库隔离、无命中处理，以及完整应用在真实存储上的行为。

## 基线核对方法

在 `22c377b` 的独立副本分别用 JDK 11、17、21 运行 `mvn -B clean verify`。读取各模块 `target/surefire-reports/TEST-*.xml` 的 `testcase` 元素，以来源键比较三组报告、源码中的 `@Test` 方法和 CSV。三者的集合及计数须一致，任何重复或缺失都要单独处理。这个基线只记录迁移范围，1.0 的测试结果随各项实现验收。
