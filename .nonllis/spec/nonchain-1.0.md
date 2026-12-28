---
applies-to:
  - "nonchain-*/**"
  - "providers/nonchain-*/**"
  - "integrations/nonchain-*/**"
  - "examples/**"
  - "pom.xml"
  - ".github/workflows/ci.yml"
  - "scripts/*modules.py"
  - "scripts/*release.py"
  - "scripts/local-docker.sh"
  - "scripts/test_local_docker.py"
  - "docs/overview/release*.md"
---

# Java 21 模块和依赖

仓库统一在 JDK 21 上构建。根 POM 只聚合 `nonchain-parent`，也可从 `nonchain-parent/pom.xml` 独立构建同一组库和示例。编译目标为 Java 21，JDK 11 和 17 应在入口被拒绝。复核 0.x 时在历史提交的独立副本中执行，见[基线核对方法](../../docs/overview/test-migration-1.0.md#基线核对方法)。

新增库时同时核对[仓库内依赖图](../../docs/overview/module-boundaries-1.0.md#仓库内依赖图)、父 POM 的模块列表和 [BOM](../../nonchain-bom/pom.xml) 的版本管理。BOM 只列库，不列示例。不要在父 POM 中反向导入继承它的 BOM，否则 Maven 无法解析项目模型。

`core` 只依赖 JDK，厂商 SDK 留在适配器。上层测试可用 `test` 范围依赖 `nonchain-testkit`。例如 Agent 的测试可以使用脚本化模型，模型层自己的测试要用本地实现，因为 `testkit → model` 已存在，反向测试依赖也会造成构建环。

## 模型调用

内置模型继承 `AbstractChatModel`。共享的 `ModelConfig` 只保存默认值，`prepare` 合并本次选项并校验规范化后的系统消息和工具配对。显式温度 `0.0` 不能被当作缺省值。能力不满足时停止分发，提供方还要在请求编码完、实际发送前检查取消。未上报的用量保留 `Optional.empty()`。

嵌套 Schema 和消息都要复制到自有容器。只读视图无法防止通过其他引用改写底层数据。特别是调用方提供的 Map 可以保存 `forEach` 收到的写入回调，稍后修改本次已经绑定的参数。

```java
// 反例。调用方可以保留写入 snapshot 的回调。
source.forEach((key, value) -> snapshot.put(key, freeze(value)));
// 在本地读取条目，递归复制值，最后只暴露不可修改的视图。
for (var entry : source.entrySet()) {
    snapshot.put(entry.getKey(), freeze(entry.getValue()));
}
```

回归时用[同步与流式并发测试](../../nonchain-model/src/test/java/io/github/nondirectional/nonchain/model/RequestIsolationTest.java)检查参数隔离，用[消息测试](../../nonchain-model/src/test/java/io/github/nondirectional/nonchain/model/MessageTest.java)验证原容器和访问器都无法改写快照。工具增量按返回字段核对序号、ID、名称和参数，避免只比较复用的分片对象。

## 结构化输出

声明 Schema 和校验返回值使用同一份宿主类型描述。读取记录组件用 `getGenericType()`，对 `GenericArrayType` 递归检查元素后再创建数组。仅用 `getType()` 会把 `List<Integer>[]` 擦除成 `List[]`，只处理 `Class` 和 `ParameterizedType` 又会误拒绝这类数组。参见[嵌套数组与路径测试](../../nonchain-model/src/test/java/io/github/nondirectional/nonchain/model/StructuredOutputTest.java)。

解析前检查停止原因。先读完一个 JSON 值并排除重复键与尾随输入，再调用业务构造器。即使第一段可用，`{"age":9} []` 也必须报解析错误，构造器调用次数为零。类型不匹配时仅返回由声明字段和索引组成的路径，如 `$.rows[1][0]`。额外字段指向父对象，避免把不可信的键名带入诊断。具体类型范围见[结构化输出](../../nonchain-model/README.md)。

## 兼容端点的请求边界

验证适配器要检查本地回环服务实际收到的请求和次数。只看 SDK 的构造参数会漏掉传输层行为。

- 自建客户端显式关闭 SDK 日志、自动重试和重定向，POST 正文只发送一次。仅设置 `maxRetries(0)` 时，OkHttp 仍可能在 `503` 和 `Retry-After: 0` 下重发。用[两个回环端点](../../providers/nonchain-openai/src/test/java/io/github/nondirectional/nonchain/openai/ProviderBoundaryTest.java)验证原地址仅一次、另一地址零次，并保留原始状态码。注入的客户端由宿主配置和关闭。
- 只跳过私密请求的观察器仍会漏掉 SDK 自带的内容日志。用[独立进程](../../providers/nonchain-openai/src/test/java/io/github/nondirectional/nonchain/openai/SdkLoggingTest.java)设置 `OPENAI_LOG=debug`，核对请求、响应和异常正文中的标记均未输出。
- 工具参数和结构化输出共用同一套 Schema 转换。SDK 对整个 Map 的默认转换会丢掉嵌套空值，使 `{"const":null}` 变成没有约束的 `{}`。递归构造 SDK 对象和数组，将显式空值编码成 `JsonNull`，在实际请求中检查节点存在且值为空。
- [流式工具测试](../../providers/nonchain-openai/src/test/java/io/github/nondirectional/nonchain/openai/StreamingToolCallsTest.java)同时断言交付顺序和合并结果。后续分片可以省略 ID 或名称，但所有分片都缺少参数时不能补成空串。协议不完整时不发送完成标记。
- 兼容重排的 3 分钟请求预算覆盖完整正文。JDK 21 的请求计时可能在响应头到达后结束，因此还须限时等待完整响应。超时和中断均取消请求，超时归类为 `TRANSPORT`，中断恢复线程标志并报告取消。用[重排回环测试](../../providers/nonchain-openai/src/test/java/io/github/nondirectional/nonchain/openai/RerankTransportTest.java)发出首字节后暂扣其余正文，确认客户端仍能返回错误并关闭。

## Agent 运行隔离

只共享定义、运行时和支持并发的模型。身份与会话归属取自宿主，以租户、用户、Agent、会话四项共同校验。每次运行独立持有消息、步骤、用量与取消信号。用[并发隔离测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/RunIsolationTest.java)的双向屏障确认两个请求同时进入模型，分别让一个请求成功、取消或抛出异常。仅依次调用两次无法暴露共享当前用户指针的问题。

自定义 `ChatModel` 可以覆盖 `prepare` 和 `capabilities`。只依赖默认实现的校验，会在模型自行准备消息时漏检。只看配置，又会忽略模型公开的更窄能力。原请求和准备结果都要按两处声明检查，并在实际调用前复核取消。准备阶段可以规范化消息，不能改写私密标记、取消信号对象、工具范围、调用配对与输出约束。

例如，纯文本引用在准备时可能变成图片。原请求通过并不代表可以发送图片。用[自定义模型测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/SingleStepTest.java)断言任一声明缺少图片能力时零发送、零步骤，两处都支持时发送一次。私密标记或取消信号被替换时同样零发送。检查实际分发次数，避免把发出后才报错的情形算作拦截成功。

## 运行循环与终态

每次分发都要重新读取模型配置和公开能力。单轮校验无法覆盖后续轮次中的撤回，沿用首轮能力会把私密消息发给已不支持私密输入的模型。准备消息也可能改变能力声明，因此在准备后再次读取。用[终态测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/RunTerminationTest.java)模拟两轮之间、准备期间分别撤回私密、工具或流式能力，断言只发送第一轮，保留已完成的步骤和用量。

同步和流式只在模型调用处分支。每个步骤都以返回的模型响应为准，先处理同组工具并按原顺序保留每个结果，再决定是否继续。下一步启动前检查取消、步数和配额。最后一个允许的请求可以成功。零配额时，窗口元数据读取异常不能掩盖配额耗尽。发生调用中断时，已完成步骤仍有各自的用量，总量保持未知。

终态由运行引擎统一发布。模型的结束分片或普通停止标记都不能提前发布运行成功事件。例如，若第二轮返回空正文，随后步骤监听器触发取消，结果仍应保留首轮的可用正文。正常完成时则应返回第二轮的空答案。分别断言回调事件与返回值的运行 ID、终态、已完成步数和正文，避免只测最后一段文本。

## 句柄与订阅

在启动运行前绑定监听器。为每个订阅保存独立游标，在同一把锁下决定谁继续交付与下一条事件的位置，释放锁后再调用用户代码。只在事件外层捕获一次异常会让前一个订阅的断言错误阻断所有后续订阅。应在每次回调处隔离非致命错误。用[句柄测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/RunHandleTest.java)让第一个监听器只在终态抛出断言错误，核对第二个监听器和完成后的回放完全一致。

取消与下一步的准入要互斥。读取宿主取消信号可能阻塞，在它返回后再次检查句柄取消。如果模型连接因取消中断，结束状态仍应是取消。如果宿主信号本身出错，也要完成等待。接受转向和决定正常结束也要互斥，避免刚接受的新消息在返回答案时丢失。用屏障控制步骤返回的时机，再同时请求转向或取消，按请求返回值核对后续发送次数和结果。

## 事件、录制与取消

可回放的 `RunEvent` 只交付进度和终态所需的元数据，例如运行 ID、步骤、动作位置、拒绝码和压缩计量。正文、思考、界面通知各走专有接收者。Trace 默认关闭。显式配置 `Telemetry.metadata(store)` 时只保存元数据。正文录制同时要求宿主提供脱敏策略、请求明确允许且运行非私密。模型准备阶段可能把指令并入用户消息。按准备后的角色录制会把系统指令当成用户文本交给策略。脱敏必须按原始消息的角色进行，实际消息数按准备结果统计。用[隐私测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/RunPrivacyTest.java)验证只准录制用户输入时，合并角色后仍不保存指令，工具参数和结果只在动作成功时交给策略，思考内容始终排除。

追踪作用域覆盖诊断、存储、终态交付。跨线程的工具准入和跨运行回放也可能触发宿主代码，读取取消信号或调用监听器前要隐藏其他运行的标识，退出时恢复原作用域。用[嵌套与回放测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/TraceScopesTest.java)和[跨线程测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ToolTraceTest.java)在已有外层运行时验证，单独检查空闲线程无法发现泄漏。

模型和工具正常返回或抛出异常时，在调用录制策略与完成事件前先确定已观察到的取消。只在下一步检查会让回调复位信号后继续执行。已取消的运行不再接受转向。如果读取信号本身异常，禁止新的操作，保留已完成的响应、工具结果和用量，配齐同组调用 ID 并记录步骤后再报告运行失败。[事件测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/RunEventsTest.java)应覆盖只抛一次的信号异常，检查成功动作仍为成功，后续处理器零调用，整次运行只发布一个终态。

持久化的 Trace 使用完整会话键和运行 ID 共同定位。JSON 编解码和不可变快照共用 `TraceValues` 的深度、字段名和字符串长度上限，避免写出无法读回的数据。脱敏失败或策略返回超长内容时丢弃整次运行已录制的正文，保留元数据。用[编解码测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/TraceCodecTest.java)覆盖边界值和超限值。

## 运行时和宿主资源

`AgentRuntime` 借用执行器、模型、存储等共享资源。`close()` 关闭新运行的入口，已接收的工作继续执行。宿主停机时要等正在进行的 `start` 返回，收齐句柄并等待所有运行结束，再释放自有资源。执行器必须执行每个已接受的任务或明确拒绝提交。静默丢弃已入队任务会让等待者无法取得终态。

异步名额从提交前占用到运行达到终态为止，包括排队时间。拒绝提交立即归还。每次运行先写入对外可见的终态，再归还名额，最后交付终态事件。先归还名额时，下一次提交可能已经成功，上一句柄却仍显示运行中。等到监听器返回再归还，又会阻止监听器提交下一次调用。用[资源所有权测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ResourceOwnershipTest.java)直接在归还时读取状态，同时验证上限为一时能在终态监听器中继续提交。

在借用线程池时，任务自身负责处理工作异常、完成等待和恢复进入前的追踪作用域。只安装虚拟线程未捕获异常处理器，无法覆盖会拦截任务异常的宿主执行器。在同一个工作线程中依次跑成功、取消、模型异常和工作异常路径，对照开启和关闭追踪时的外层标识。

## 工具定义与参数绑定

`Tool.define` 和 `@ToolDef` 共用一个输入记录、字段树与处理器调用路径。按类型把 `ToolContext` 注入到注解方法，参数位置不影响模型看到的 Schema。宿主可以检查目录，不能通过目录直接调用处理器。拒绝重复名称、非法方法签名和无法绑定的字段，防止模型选中一个名字、实际执行另一个处理器。

`ToolParameters` 只在工具输入模式中扩展集合、可选字段和字符串键的映射。动态值限定为 JSON 数据，数字保留精度，字段值不能指定宿主要构造的 Java 类型。集合去重也会调用宿主记录的 `hashCode` 与 `equals`。与构造器一样，普通异常只报告声明的字段路径，不能附带含有原始参数的异常原因。用[绑定测试](../../nonchain-model/src/test/java/io/github/nondirectional/nonchain/model/ToolParametersTest.java)同时检查工具可接收动态对象、结构化输出仍拒绝动态对象。

迁移时要对照旧断言核对 Schema 和实际绑定。只验证数组的总和或列表的长度会漏掉顺序颠倒。用[工具定义测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ToolSchemaTest.java)分别断言两种入口的元素值与顺序。整数列表生成 `integer` 并拒绝小数，浮点列表使用 `number`。旧版整数列表曾声明 `number`，收窄模型可提交的参数要在[迁移清单](../../docs/overview/test-migration-1.0.md)登记为主动变更。

## 工具发现、资源与执行授权

每轮从同一份发现结果生成模型 Schema 和执行允许集合。带目标的调用还要命中本轮给该工具开放的具体候选。用宿主的会话身份和原始资源键读取资源。按名称重新创建同类型的键也不能取得句柄。准备回调和开始事件可能撤销权限，返回后必须在发起下一项操作前复核。重放进度的订阅者可能稍后才收到事件，需要同步拦截时用授权策略或准备回调。

原始业务字段和实际绑定的字段都要授权。例如输入映射按 `safe, admin` 排列，记录构造器换成 `TreeMap` 后第一项是 `admin`。用 `raw.equals(effective)` 跳过复核会误放行依赖遍历顺序的处理器。目标字段被替换时直接拒绝。用[撤权与归一化测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ToolAuthorizationTest.java)检查拒绝码、事件与处理器调用次数。

从声明的记录字段直接生成不可变参数视图。先写 JSON 再解析会让合法的长数值因科学计数法的指数增长而超出解析上限，例如 997 个 1 后跟 `e10`。保留原始输入限制，并用[参数测试](../../nonchain-model/src/test/java/io/github/nondirectional/nonchain/model/ToolParametersTest.java)核对精度和嵌套集合的不可变性。读写共用 `OutputJson.MAX_NESTING_DEPTH`，进入对象或数组时计深。只在访问子元素时检查会放过最内层为空的越界容器。用[结果往返测试](../../nonchain-model/src/test/java/io/github/nondirectional/nonchain/model/ToolOutputTest.java)验证 128 层可读回、129 层不能写出。

## 拦截器如何处理工具结果

前置拦截器只能继续或拒绝。后置链只接收 `ToolResult.Executed`，不允许改写拒绝与取消。失败回填的公开文字由宿主显式提供。成功的业务值也可能恰好是 `TOOL_DENIED`。用结果类型决定回填、通知与 Trace 状态。每次后置处理都可能改变权限，最后一个回调返回后也要复核，防止把尚未完成检查的内容交给模型和录制策略。

只限制回调的返回类型仍会漏掉异常路径。例如后置回调对已取消的缓存任务调用 `future.join()` 会抛出 `CancellationException`。直接把异常传到工具分发器会终止整组调用。准备回调和拦截器必须先核对当前运行的取消信号，独立依赖取消只让本次调用失败。用[双调用回归测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ToolInterceptorsTest.java)核对这两条路径的第二个处理器调用次数、回填 ID 和下一轮模型发送次数。

## 并行工具、停止信号与进度

并发上限作用于每次运行的一组调用，默认值 1 保留串行。并行时按空位启动工作，在工作线程中调用同一个校验与执行入口。已经占用宿主单线程池的运行不能再把工具排进该池，推进运行的线程和工具线程都不能等待自己的句柄。按原位置保存结果，收齐整组再进入下一步。用屏障让第一项等待第三项、第二项提前完成，分别检查并行峰值、空位补充、事件起止和最终 ID 配对。

读取宿主信号的入口必须一致。若只在驱动循环捕获异常，处理器可能先消耗一次性故障，把它变成单项失败，其他工具则继续执行或一直等待。在第一个读到异常的线程上记录故障并通知同伴停止。保留已完成的成功，因故障协作退出和排队的操作回填失败，整次运行仍以 `FAILED` 结束。工作线程遇到致命错误时，也要在等待同伴退出前通知它们停止。用[并行回归](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ParallelToolsTest.java)和[模型事件测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/RunEventsTest.java)分别覆盖框架、处理器和模型先读到故障的顺序。

同一订阅按发布顺序串行交付，回调线程可以变化。同一运行中，工具一的监听器也可能排空工具二刚刚发布的事件。只核对运行 ID 会误用工具一的追踪位置。仅在直接交付本次发布事件时保留当前作用域，排队事件和历史回放隐藏当前标识，回调结束后恢复。

## Skill 发现与运行内指令

以本轮可见的 Schema 为上限，在加载前后、组装和发送前同时复查发现权限及原调用权限。仅复查带调用 ID 的执行授权会漏掉单独撤销发现权限的情形。若本轮发现时已隐藏，即使发送前恢复权限也不能重新注入。加载前拒绝时不读取正文。加载期间才撤权时丢弃结果。组装后撤权则停止发送含正文的副本。用[撤权与隐私测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/SkillAuthorizationTest.java)分别断言读取次数、实际发送次数和模型所见角色。

并行激活在本次运行暂存结果，完整工具组回填后按原位置登记插入点，下一组可以复用调用 ID。激活进度只含运行 ID、步骤与位置。指令仅进入模型工作副本，录制原消息时不能把它当作用户输入或系统原文交给策略。

默认系统角色的 Skill 位于工具回执之后，即使它是唯一的系统消息，也要在准备前后核对配置及模型声明的多系统消息能力。起始能力不足时使用带框架来源标识的用户消息。若准备中撤回该能力，停止发送过期副本。用[激活测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/SkillActivationTest.java)覆盖没有 Agent 系统指令的情况，避免仅按系统消息数量判断。

## 会话加载与归属

在运行获准、监听器绑定并检查取消和调用额度后，按 `SessionKey` 加载一次。键的四项值都相等才能使用快照里的版本和交互。直接替换为存储返回的整个快照会让工具拿到上次请求的身份对象。授权、处理器和 Trace 始终使用本次宿主提供的身份。用[会话测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/SessionScopeTest.java)预填同值但不同实例的身份，分别检查发现、执行授权和处理器收到的对象。

存储返回错误归属、空值或抛出非致命异常时，模型零发送，运行以 `SESSION_LOAD_ERROR` 报告失败。只捕获 `RuntimeException` 会使 `IOError` 绕过同步终态。加载完成后先检查取消，私密请求禁用原始诊断，虚拟机错误和线程终止仍向外传播。

按键清空也要递增版本。如果删除最后一条消息后将版本重置为零，清空前持有零版本的写入者便可以恢复旧内容。用[内存存储测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/InMemorySessionStoreTest.java)同时检查清空空会话、清空非空会话、读取旧快照，以及拒绝旧版本追加。

## 确认会话提交与持久化

接受最终答案后关闭取消与转向入口，按加载版本只追加一次真实交互。存储在完成后返回恰好递增一的版本，随后才能发布成功状态、终态事件和根 Trace。旧版本冲突表示本批次未写入，其他异常可能只是回执丢失，不能推断回滚或重跑模型与工具。用[提交测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/SessionCommitTest.java)阻塞写入并检查成功尚未发布，再分别模拟冲突、异常和回执不符。每种故障都要让模型先调用工具再回答，同时核对模型两次、处理器一次、追加一次和两步累计用量。只有文本回复的测试无法暴露处理器重放。

真实交互按来源收集，不从模型请求末尾截取。真实转向会落入本次批次，框架追加的收尾提示即使也使用用户角色仍不能入库。当前录制许可仅覆盖本次运行，历史只参与实际模型输入条数的统计。用先私密后允许录制的两次调用核对策略接收的原文。

`TranscriptCodec` 的格式版本与并发版本独立。拒绝旧记录的缺失版本、未知字段和不完整工具组。URL 图片保留引用，内联图片保留媒体类型和字节。仅在 Java 字符串之间读写会漏掉孤立 UTF-16 代理项经过 UTF-8 持久化时被替换的问题。用 `StoredJson` 直接生成 UTF-8 字节，并在[格式测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/TranscriptCodecTest.java)中将 JSON 实际转成字节再读回。

## 外部操作与回执

按运行、步骤和组内位置拒绝重复执行。事件与 Trace 公开这些位置，直接拼接会暴露幂等标识。为受控操作独立生成随机标识，开始与终结记录、处理器和本次运行结果使用同一个值。模型的调用 ID 只在组内配对。持久记录只有开始状态时先核实外部结果，禁止推断未执行或自动重放。

处理器返回后先确定取消和记录返回事实，再校验和转换正文。记录回调和格式化访问器都能撤权。[记录与撤权测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/SideEffectRecordingTest.java)在这两处分别撤权，验证先撤权时访问器零调用，操作保留已返回，模型、Trace 和会话不含被拒绝的内容。

处理器抛错导致外部结果未知时，先停止同组新操作并通知同伴，再读取宿主取消信号和写入状态。把可能阻塞的信号读取放在前面，其他同伴完成时会让排队操作启动。用[并行恢复测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/SideEffectRecoveryTest.java)让信号读取等候同伴停止，断言第三个处理器零调用、同组结果齐全，并单测已生效的宿主取消优先于故障。

同伴故障会要求工具停止，但不能单凭这个信号把运行标成取消。只检查抛错线程又会漏掉其他在途回调的真实取消。引擎在每个交付点单独核实宿主信号，包括记录回调抛错和普通工具抛出取消异常的分支。用首项 `ToolFinished` 作屏障，让另一项发出取消，再由监听器复位，验证终态仍为 `CANCELLED`。纯协作退出的对照组应保留原故障。

工具读取的一次性取消信号可能在处理器退出前就已消耗。第一次读到真实取消时要记住来源，避免误判为独立依赖的取消。模型的实时读取保留原契约。[单步测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/SingleStepTest.java)中的模型临时读到真，再复位并返回正常答案，运行仍应正常完成。

## 动态资料、可见上下文与私密输入

配置 `ContextProvider` 后，创建运行时就按私密请求处理，不能等到资料成功返回后才关闭原始诊断和正文录制。这样前置会话读取失败与空资料快照也受保护。模型配置和实时声明都允许私密输入、运行获准且有调用额度时才加载一次。零调用配额时，窗口元数据读取的非致命异常不能改变配额耗尽的终态。用[资料测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ContextProviderTest.java)检查同名会话并发、相同身份两次加载刷新、双轮共用同一快照和零额度零读取。

`RunState` 只跟踪本次运行。先在本轮工作副本按完整工具组插入 Skill，再拼接前缀和已加载历史。先加入可变长度的前缀会让 Skill 的位置偏移。用户可写资料以 JSON 字符串数组放在独立用户消息中，适配器准备结果只允许在本次原始用户输入内部规范化内容。单独比较系统消息和工具消息两组内容会漏掉跨组移动，单比角色也无法发现转向和收尾换位。[组装测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ContextAssemblyTest.java)同时检查历史工具组、转向和收尾，确认会话只新增真实交互。

宿主参考资料和隐式委派结果写入模型可见 JSON 前，按 `StoredJson.MAX_STRING_LENGTH` 检查每个业务字符串。超过 20,000,000 个 UTF-16 代码单元时，用固定占位替换整项，保留数组位置、委派 ID、结果状态和同批其他内容。持久化编解码器严格拒绝超限字符串。用[参考资料边界测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ContextProviderTest.java)核对恰好达到上限和超限的两项，用[隐式交付测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/BackgroundDeliveryTest.java)核对同批正常结果与父运行终态。

Skill 策略回调也可能撤回模型的私密、流式、工具或多系统消息能力。读取模型声明期间也可能反向撤销 Skill。交给 `prepare` 前和实际发送前都要在读取两处能力声明的前后复核授权。仅拦截发送仍可能把资料交给已经无权处理的准备函数。私密适配器还能从 JVM 接口抛出带正文的受检异常，须返回统一失败结果并保留终态和 Trace。用[本地兼容端点](../../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/ProviderPrivacyTest.java)分别接收同步和流式请求，在错误正文回显资料标记，核对适配器观察器、Agent 录制策略和诊断零调用，进度、Trace 和公开错误不含标记。

## Token 预算与计量

预算检查以 `ChatModel.prepare` 返回的可见输入为准。配置和实时声明都需明确支持 `MEASURABLE_INPUT` 并给出窗口，取较小窗口。在校验预留前把交集写入结果与 Trace，任一窗口未知时交集也未知。先将本次输出上限设为预留、默认值和两处已知上限的最小值，再准备请求。输入上限仍需扣除完整预留。例如窗口 100、预留 20、默认输出 12 时，实际只允许模型生成 12，输入 80 可发，81 停止。用减法计算可用量，避免估算值与预留相加导致 `Long.MAX_VALUE` 溢出。

估算器是可读取私密资料的受信边界。必须按本轮准备请求时绑定的 `ModelConfig` 选择编码。在估算中重读 `model.config()` 会在短暂切换时把较大的请求按另一种编码放行。[分发回归](../../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/ProviderBudgetTest.java)覆盖两种传输。按本轮已授权的 Schema、规范化消息和传输模式估算，估算器和模型开始监听器返回后均须重新检查两处模型声明、Skill、授权工具和取消信号。过期的计量不能授权另一个模型或一份改写后的请求。[预算测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/TokenBudgetTest.java)在这两个时间点分别切换模型、窗口、工具和权限。超限时不启动本次模型调用，保留有效估算和已完成步骤的实际用量，不重放[并行工具](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/SideEffectRecoveryTest.java)。

[Jtokkit 适配器](../../integrations/nonchain-jtokkit/README.md)按普通文本模式计量特殊词元字面量。不能用 Schema 的脱敏字符串、工具名称或图片 URL 长度代替完整输入计量。[兼容服务测试](../../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/ProviderPrivacyTest.java)核对同步与流式实际发出的单次上限，接着直接复用同一模型，确认默认值和观察权限没有被覆盖。

## 工作副本压缩与摘要

超限后在本次运行的工作副本上依次移除低相关资料、缩短长工具结果、摘要较早的完整交互。每次缩减都重新准备和计量，只有满足预算的副本才能沿用。按原始顺序记录已覆盖的历史消息数和本次工具组数。两轮工具可以复用同一调用 ID，以 ID 去重会漏掉第二份结果。[连续压缩测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/IncrementalSummaryTest.java)检查第一次摘要和第二组原文共同进入第二次摘要，失败时第一份仍有效。保留当前约束和工具配对，摘要按不可信资料处理。用原始交互提交会话。

摘要模型独立检查私密能力、窗口和输出上限，不带工具，不递归压缩。计入实际调用次数和总用量，先为主模型留一次调用。测试资料隔离时应允许摘要请求通过自身预算，否则即使错误选入图片，发送计数仍为零。[图片边界测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/CompactionGuardTest.java)既检查摘要估算次数，也在有效文本之后插入图片，确认摘要请求不含图片、网址和后续消息。

准备、计量和发送前要在主请求复核的前后核对摘要模型声明，最后只检查授权和取消。只有一个模型时，授权查询和能力读取相互影响。有两个模型时，主模型读取也会让摘要模型的检查过期。例如摘要窗口 100、预留 20、估算 80，主模型查询阻塞期间摘要窗口缩至 80，原先能发送的请求必须拒绝。[两个模型的交付测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/SummaryHandoffTest.java)还在最后一次摘要声明读取时撤销工具权限，要求同样停止。多个服务的读取不能构成原子授权，受理时的最终准入由宿主与接收服务保证。

## 个人资料的归属和写权限

工作空间和长期偏好分开存储，使用租户、用户、Agent 三个字段确定归属，保留内容的来源会话和运行 ID。会话名不参与查找。例如同一用户在 `home` 记下绿茶，在 `new` 可直接读到，另一租户的同名用户读不到。按预期版本更新，遗忘后清空内容和来源并递增版本。直接删除版本会让持有初始版本零的旧请求重新写入。用[跨会话测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/PersonalContextTest.java)和[版本测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/LongTermMemoryTest.java)核对读到的内容、真实作者和竞争中获胜的版本。

操作标识用于核对执行状态。若凭标识允许写入，准备和后置回调也能改变数据。写许可仅交给执行中的副作用处理器，返回时先关闭许可再记录结果。存储复核实际工具调用、操作权限和版本时，向策略传入 `context.withoutToolAccess()`。仅把参数声明为 `RunContext` 仍允许回调转型为 `ToolContext`。只检查工具拦截器会漏掉读、列举和写入时的存储策略。例如策略拒绝修改偏好时也不能借用同一许可改写文件。参见[回调与过期测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/MemoryUpdateTest.java)。

写入时保留首次拒绝及其原因。只用布尔结果会把策略异常降为普通拒绝，或让自定义处理器把 `DENIED` 作为成功文本返回。用[单次拒绝测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/WritePermitTest.java)在最后一次存储检查中撤权一次，断言版本不变，拒绝码保留且后置调用为零。真实取消或操作记录故障优先，核对动作、事件和运行终态。每种独立授权场景要用新许可并检查策略调用次数，复用已被拒绝的许可会跳过下一项验证。

## 父子运行与委派结果

一次委派创建一个独立子运行。用父运行 ID、步骤和组内位置关联子运行 ID，按各自的会话键保存 Trace。模型可以在后续步骤复用调用 ID。只用调用 ID 关联会串用授权和回执。父结果汇总各次真实调用的用量，零发送不影响已知用量，实际调用缺少用量时总数保持未知。参见[父子终态与用量测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ChildRunTest.java)。

父历史默认不传。选择历史时按原先的顺序保留完整工具组，并持续复核本次运行中已交付回执的授权。例如先让写作任务交付草稿，再让校对任务选取历史。如果选择期间撤销草稿权限，只校验校对任务会把已撤权的正文交给另一个模型。用[历史选择测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ChildRunContextTest.java)分别在选择前后、估算、摘要和实际分发前撤权，检查校对模型零发送。在子作用域复核父级 Skill 时用 `TraceScope.hideForeign(parent.id)` 隐藏子 Trace，退出后恢复。

后台任务的运行 ID 要完整保留到后续请求。只按文本是否为 UUID 判断，会阻止普通工具结果按预算精简。先按步骤和位置核对后台记录，再按回执消息的对象身份跳过摘录和摘要替换。用[预算测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ChildRunBudgetTest.java)对照两种回执。已登记的任务在排队时被取消，也要保存已启用的子 Trace 和零步骤取消终态，不能发出启动事件。父任务须等已启动的工作退出，参见[后台退出测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ChildProgressTest.java)。

### 后台排队与单次交付

每个父运行独立限制后台并发。入队、按序补位和关闭准入共用一个同步边界，锁外执行策略、进度回调和等待。显式等待超时只结束这次等待。父级收集整批结果用同一个单调时钟截止时间。到期先清空排队项并通知活动工作停止，再在锁外发布排队项终态。逐条重新计时会让后排任务额外占用一整段等待时间。用[后台队列测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/BackgroundQueueTest.java)核对已完成结果、未启动项零发送和下一批准入。

子任务复核父级授权时保留原身份、会话、工具参数和记录关联，向回调传递当前工作线程对应的 `workerCancellation`。例如批次超时只停止子任务，若照搬父级取消信号，正在轮询信号的授权回调会一直阻塞，父运行也无法退出。候选发现、具体委派、先前交付的回执和继承的 Skill 都要遵守这条约定。回到父级交付时仍用父级信号，避免把子级停止误报为父级取消。用[停止信号测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ChildCancellationTest.java)验证回调能退出、父任务仍可继续。

控制工具按本轮允许目标与本次父运行的后台记录求交。轮询未完成时保留领取权，终态获取与隐式交付共用一次原子消费。显式回执按获取步骤进入真实交互，隐式结果只进入工作副本。例如第一步启动、第三步领取的正文到第四步才能作为先前交互被选取。使用该正文时同时复核原委派和获取调用，按启动步骤判断会把尚未交付的内容算入历史。参见[并发领取和历史复核测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/BackgroundDeliveryTest.java)。

### 委派撤权与结果领取

本轮发现只限定可执行范围。模型返回、尝试回调、前置拦截器和开始事件结束后，重新核对具体候选、原始参数和绑定值。登记后还要核对宿主分配的子运行 ID。原委派和控制策略都可能阻塞。只在获取检查后补查原委派，容易遗漏补查期间撤销的获取权限。按原委派、具体控制的顺序检查并复核两份权限，转向写入、结果领取和显式回执再次使用前都以具体控制检查收尾。多次查询不能锁定外部授权状态，实际受理由宿主和接收服务保证。

显式等待返回后先复核，再用 `consumed.compareAndSet(false, true)` 领取。提前占用会让一次被拒的获取挡住其他获准读者。进入后置处理后，每次回调返回都要复核。此时撤权须丢弃正文并保留已领取状态，避免隐式收集再次交付。隐式拒绝用 `RunEvent.ToolDenied` 按原委派步骤和位置报告一次，不重复发布工具起止事件。用[委派撤权测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/DelegationAuthorizationTest.java)在两份授权查询期间分别撤销另一份权限，核对子模型没有收到拒绝的转向消息、下一位获准读者能领取、失去权限的回执不会写入会话。

## 敏感工具的单次审批

`requiringApproval()` 和 `@ToolDef(approvalRequired = true)` 只增加本次调用的批准条件。涉及外部写入时另行声明副作用。用 `ApprovalRequest` 的对象专属决定领取一次回复。即使模型重新使用调用 ID、工具和参数，也不能把上次决定交给新请求。比如后台 writer 返回草稿后，由父运行申请发信。内容变化须重新申请，发送前还须有权使用原草稿。参见[委派与发信](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/DelegatedApprovalTest.java)。

先通过发现、具体动作授权与前置拦截，再向宿主提交原始字段和实际绑定值。批准返回、开始事件交付、写入外部操作意图后，均须复核来源、候选、具体参数和停止信号。对原绑定对象重新取值，递归比较字段、集合顺序和浮点正负零。只用 `Map.equals` 会忽略顺序，转成十进制会丢失负零。记录访问器和授权查询都可能阻塞，将参数检查放在两轮授权之间，以本次动作的授权收尾。登记后拦住的动作记为 `NOT_STARTED`。用[授权时序测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ApprovalAuthorizationTest.java)在回调内撤权，核对处理器零调用。最终受理仍由外部服务校验权限和幂等性。

待决计数覆盖同一父运行及其子运行，在清理时归还。人工拒绝只拒绝该项，已确认失去必需的委派权限要通知同一运行和后代退出审批。早期实现只等待成功回调，遗漏了执行器拒绝调度时单独失败的从属阶段。转发异常还可能触发宿主的异常文本方法，单参数 `anyOf` 也可能继承宿主覆写的阻塞方法。用 `handle` 收敛渠道异常，仅读取从属阶段的完成状态和成功结果。可中断的限时等待由框架负责，渠道自身的 `InterruptedException` 只导致本项 `TOOL_AUTH_ERROR`。迟到回调不得捕获运行或请求，审批内容与渠道故障详情不得进入事件或 Trace。用[渠道回归测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ToolApprovalTest.java)对照真实中断、渠道中断、回调调度失败和异常文本再次抛错。

## 工作流的步骤、快照与录制

`Workflow<S>` 只依赖 core，定义可以复用，每次运行独立生成运行 ID、步数、历史和录制数据。成功返回有效状态后先记入执行记录和历史，再执行路由。路由失败仍须保留这一步。例如上限为 2 的评审分流执行 `check → hold` 后直接结束，不能在第二步返回时判超限。仅当准备启动下一节点时检查上限。待执行节点只出现在失败定位中，不追加节点开始事件、完成记录或 Trace 节点。参见[步数回归](../../nonchain-workflow/src/test/java/io/github/nondirectional/nonchain/workflow/StepLimitTest.java)。

默认状态应当完全不可变。记录中的列表、数组仍可修改，宿主应为这类状态配置独立的业务快照。例如 `List<String>` 可用 `snapshot(ArrayList::new)`，嵌套列表还需复制内部成员。历史、每位订阅者、授权的节点输入输出必须分开取样。某次事件取样失败时只发元数据，历史取样失败则停止并保留已完成的步骤。早期只清理脱敏策略自身的失败，遗漏了后续历史取样失败时暂存的旧状态。交付 Trace 前应统一检查并清除整次录制的状态内容。参见[可变成员和共享引用](../../nonchain-workflow/src/test/java/io/github/nondirectional/nonchain/workflow/StateSnapshotTest.java)与[录制失败和嵌套作用域](../../nonchain-workflow/src/test/java/io/github/nondirectional/nonchain/workflow/WorkflowTraceTest.java)。

公开异常信息按运行 ID、节点和错误分类定位。原异常仅交给可信诊断，避免将异常正文写入失败事件或 Trace。`Error` 清理作用域后原样抛出。只有启用录制的业务节点和路由暴露当前标识，嵌套运行关闭录制也须遮蔽外层标识，退出时恢复。录制状态要求每次运行显式允许并配置脱敏策略。用[错误与诊断测试](../../nonchain-workflow/src/test/java/io/github/nondirectional/nonchain/workflow/WorkflowFailureTest.java)对照同一原异常、失败结果和节点 Trace。

## 文档来源和切分

基础文本路径只需要 `document` 和 `core`。格式读取器由应用显式选择，用可选依赖隔离第三方库。跨模块组合语义或结构化切分时，模型调用留在应用。仓库外先只声明 `nonchain-document`，运行[两个纯文本示例](../../nonchain-document/README.md)，再用[七份原件](../../nonchain-document/src/test/java/io/github/nondirectional/nonchain/document/DocumentSamplesTest.java)验证正文、页序和片段来源。

结构化输入须按正文中的引用顺序读取。仅投影段落文字会漏掉 Word 内容控件中的嵌图和嵌套正文，按文件中的图片集合补齐又会改变次序或引用次数。用[包含表格和嵌套控件的样本](../../nonchain-document/src/test/java/io/github/nondirectional/nonchain/document/DocxDocumentReaderTest.java)检查同一图片两次出现、段内前后文字及正文块号。普通 PDF 不调用 OCR，扫描件未配置引擎时保留原有稀疏内容。配置后逐页识别。空白页可返回空字符串，进程超时、异常和缺失结果必须中止，不能把缺页文档作为成功结果交付。

OCR 正文读取和终止进程同时失败时，读取异常是主异常，进程清理异常附入 `getSuppressed()`。读取成功后清理失败直接报告。用[OCR 测试](../../nonchain-document/src/test/java/io/github/nondirectional/nonchain/document/OcrEngineTest.java)模拟进程无法终止，核对两条路径的异常优先级。

`chunkIndex` 是最终交付顺序。页和行从 1 开始，元素、片段及 UTF-16 偏移从 0 开始。切分预算包含重叠，重叠不得阻止下一片前进。保留分隔符时，避免把窗首空格单独切出再过滤掉。例如大小 4、无重叠切分 `abcd efghi` 应保留第二片的首空格。组合切分只对文字递交下一级，原子片的预算判断仍要贯穿所有层，不能为了标记超长而把表格或图片发送给模型。

单一元素中继续切分原文时累加 `partOffset`。生成文字与来源段没有逐字对应关系，即便再次切分也只保留原来源段的 `segmentOffset`。例如首级按 4 切分，模型再按 2 接收，第三段起点为 4。不能把子段的 0 当成原文位置。跨多个无坐标元素合并时保留首末元素范围，省略单一元素和精确偏移。参见[组合切分](../../nonchain-document/src/test/java/io/github/nondirectional/nonchain/document/CompositeDocumentSplitterTest.java)与[模型生成和回退](../../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/ModelDocumentSplitterTest.java)。

## 版本化入库

宿主先按授权绑定 `KnowledgeScope`，仅把该范围的存储视图交给索引。租户、知识库、文档 ID、版本和从零开始的序号共同组成引用。不能用正文散列去重，同一段说明可能同时出现在文档开头和结尾。也不要用冒号拼接字段，`a:b` 加 `c` 与 `a` 加 `b:c` 的边界会消失。使用结构化的 `DocumentVersion` 和 `ChunkRef`。标识、正文与字段名均须非空白，附加字段的字符串值允许空白。参见[来源与快照测试](../../nonchain-rag/src/test/java/io/github/nondirectional/nonchain/rag/IndexedDocumentTest.java)。

在读取存储前固定全部输入，按原顺序批量向量化。若每批成功就写入，第二批缺项时读者会见到不完整版本。全部批次通过个数、维度与非零检查后，调用一次 `putIfAbsent` 发布整版。提交回执丢失时可用同一版本重试。并发计算允许产生不同向量，索引先核对存储返回的键。键错误属于存储契约异常，抛出 `IllegalStateException`。同一键下原文、顺序或字段不同才抛出 `VersionConflictException`，提示调用方使用新版本。用[故障重试](../../nonchain-rag/src/test/java/io/github/nondirectional/nonchain/rag/KnowledgeIndexTest.java)和[同步写入](../../nonchain-rag/src/test/java/io/github/nondirectional/nonchain/rag/ConcurrentIndexTest.java)检查批次间不可见、唯一赢家与回执丢失。

## 召回、评分和相邻片段

每路召回、融合候选数和最终条数各设上限。Java 客户端对两路完整结果检查范围和引用一致性，再对合法结果截窗。只检查截窗后的片段会漏掉窗外同引用的矛盾正文。例如向量路按顺序返回 B、A，词项路也返回 A，两个 A 的页码不同。即使向量窗口只有 1 也要拒绝整次检索，评分和成功遥测都应为零次。参见[窗外冲突测试](../../nonchain-rag/src/test/java/io/github/nondirectional/nonchain/rag/RetrieverTest.java)。

融合后先交付完整候选批次，重排完成才截取最终结果。提前取前三会让第四名失去进入前三的机会。评分服务只能通过批次下标选择原引用和字段，不采纳响应附带的替代正文。用[回环映射测试](../../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/RerankMappingTest.java)发送相同原文、不同页码的两个片段，验证响应下标 2、0 能分别回到第 9 页和第 7 页。相邻片段按完整文档版本查找，边界标志检查实际请求窗口以外的内容。

诊断与遥测分开启用，只交付统计和固定名称。遥测回调处隔离非致命错误，避免监听器的断言错误吞掉业务结果。只捕获 `RuntimeException` 会漏掉该路径。负向测试应在回调中计数并在调用结束后断言，防止回调内的 `fail()` 也被隔离。

## 检索过滤与 Elasticsearch

把租户和知识库绑定到宿主认证的存储视图。调用方提供的 ID 和字段条件只能缩小范围，片段属性中的 `tenant` 或 `kb` 只是数据。先取前一名再过滤会丢失本应入选的第二名。应在两路查询内分别限制范围、文档、片段与字段，再复核返回的实际来源。用[同一物理索引的多范围测试](../../integrations/nonchain-elasticsearch/src/test/java/io/github/nondirectional/nonchain/elasticsearch/ElasticsearchIT.java)确认完全不匹配时评分调用为零。

按最佳片段选出 N 个父版本、每版取 N 个片段时，返回给客户端的内容可能超过 N 段。先用 `new Recall(vectors, keywords)` 检查两路完整来源，再调用 `limit(windows)`。否则向量路第 3 名与词项路第 1 名引用相同、正文不同，窗口设为 2 时会漏检。显式排序后内层 `_score` 可能为空，分值读 `sort[0]`，校验片段位置、文档版本、总数与分片状态。参见[响应完整性测试](../../integrations/nonchain-elasticsearch/src/test/java/io/github/nondirectional/nonchain/elasticsearch/ElasticsearchRecallTest.java)。

有限且非零的浮点向量也可能在后端求模时溢出或下溢。应对写入和查询向量都以双精度求模，使用单位向量评分，另存未经改变的原数组。用 `Float.MIN_VALUE` 和 `Float.MAX_VALUE` 同时测试回读与检索。元数据数值范围比较不能先转双精度，`9007199254740993L` 必须大于 `9007199254740992.0`。用[数字排序对照](../../integrations/nonchain-elasticsearch/src/test/java/io/github/nondirectional/nonchain/elasticsearch/NumericKeyTest.java)与真实服务的字段真值表共同复核。

JDK 21 的 `HttpRequest.timeout` 可能在收到响应头后停止计时。只让测试服务器延迟响应头，无法发现正文停顿造成的无限等待。对完整响应的异步结果设置时限，超时和中断都取消请求。用上述回环测试先发送首字节再等待闩锁，验证客户端在放行余下正文前就能超时并关闭，评分和成功遥测都未调用。写入大小上限也应覆盖读取端限制，不能以节点接受请求作为能够回读的依据。

## 回答与引用

用重排和截断后的有序片段同时构造请求与来源列表。只按正文反查位置会混淆同文不同段和多个版本。模型返回的文档名与序号都只当正文。用[回答来源测试](../../nonchain-rag/src/test/java/io/github/nondirectional/nonchain/rag/RagPipelineTest.java)把第 4 名提到第 1 名，确认实际模型输入和引用列表都是 4、1、2，未入选片段不进入请求。

用固定系统消息声明资料用途，正文逐段按用户角色交付，身份与索引字段不额外发送。私密请求需要模型配置和实时能力同时允许，准备前后都要检查。若准备步骤把两个片段调换，照原顺序返回来源会让引用失真。发送前校验解析默认值后的完整请求，用[隐私用例](../../nonchain-rag/src/test/java/io/github/nondirectional/nonchain/rag/RagPrivacyTest.java)验证改写顺序或撤销私密能力时零发送。不能只检查私密开关。还要将合并了默认值的请求对照实时输出上限复核，默认值 512 超出上限 64 时，准备前和准备后都应停止分发。失败用固定原因，不复制模型或评分异常。空白回答与被截断的回答分别报告 `EMPTY_ANSWER` 与 `TRUNCATED`，只返回响应阶段会让调用方无法区分。

`NO_MATCH` 表示当前授权范围内没有最终候选。重排返回空列表也应复核存储范围，再决定能否返回空命中。[范围变化测试](../../nonchain-rag/src/test/java/io/github/nondirectional/nonchain/rag/RagConcurrencyTest.java)在重排和生成期间切换范围，确保没有错误的成功状态。回答模型仅在有候选时调用，截断、工具请求与空白回答不能代替成功或无命中。用[回环端点](../../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/CitedAnswerTest.java)同时核对模型收到的消息、来源回查和无命中时的实际请求数。

## JDBC 版本、归属和资源关闭

宿主提供每次独立借用的自动提交连接。保持 `jdbc → agent` 的生产依赖方向，批次和运行树的编解码、系统角色限制、工具组完整性与运行 ID 校验留给 Agent 的编码适配。完整归属按租户、用户、Agent、会话的长度和字符单元保存。只用拼接字符串、默认排序规则或固定长度摘要判等会混淆分隔符、大小写或尾部空白。摘要只用于索引，实际读写逐字节复核原键。用[会话契约](../../integrations/nonchain-jdbc/src/test/java/io/github/nondirectional/nonchain/jdbc/SessionStoreContractTest.java)和[运行记录契约](../../integrations/nonchain-jdbc/src/test/java/io/github/nondirectional/nonchain/jdbc/TraceStoreContractTest.java)在相同外部会话名与相同运行 ID 下检查每一维的隔离。

首次建归属、锁定行、检查版本与追加批次在同一事务内。清空也递增版本。读取时用同一语句关联版本与所有批次，缺批不能当成空历史。先查版本再独立查消息会在清空期间拼接两份快照。用[并发用例](../../integrations/nonchain-jdbc/src/test/java/io/github/nondirectional/nonchain/jdbc/JdbcConcurrencyTest.java)同时跑首次写入与已存在记录的多写入者竞争、读与清空交错。提交之后丢失回执是未确认写入，禁止当作版本冲突重放。回滚成功后才能恢复自动提交，回滚失败时重设可能提交残留写入。

驱动的非致命错误和附加异常都不能传入公开诊断。只在操作体内净化异常会漏掉资源关闭故障。依赖 `getSuppressed()` 寻找致命错误也不可靠，异常可关闭附加记录，重复抛同一实例还会触发自抑制错误。在[统一关闭逻辑](../../integrations/nonchain-jdbc/src/main/java/io/github/nondirectional/nonchain/jdbc/JdbcWork.java)中明确执行一次关闭，在分类之前传播原始虚拟机错误或线程终止信号。用[故障注入](../../integrations/nonchain-jdbc/src/test/java/io/github/nondirectional/nonchain/jdbc/JdbcFailureTest.java)覆盖连接、语句和结果集发生双重故障的情况。

[JDBC](../../integrations/nonchain-jdbc/test-jdbc.sh) 和 [Elasticsearch](../../integrations/nonchain-elasticsearch/test-elasticsearch.sh) 共用[容器脚本](../../scripts/local-docker.sh)。仅检查 `127.0.0.1` 无法排除远程守护进程。先固定本机 Docker Unix 套接字，再创建临时容器并验证随机回环端口。启动可能在返回容器 ID 前中断，用独立目录下的 `--cidfile` 记录本次创建的容器，退出时只按有效的完整 ID 清理。用[命令替身](../../scripts/test_local_docker.py)验证远程目标零启动、非法端口零连接，以及第二次启动失败时仍会清理首个容器。

## 应用入口、最小依赖和跨模块追踪

每个[应用入口](../../examples/quickstarts/README.md)应有一条可重复执行的命令，入口和验收测试调用相同的业务代码。选用确定性模型、合成输入和受控的失败，保留框架真实的授权、调用和状态转换。例如[审批用例](../../examples/quickstarts/agent/src/test/java/io/github/nondirectional/nonchain/examples/agent/ApprovalExampleTest.java)在收到审批请求后再读取等待状态，同时计数处理器与副作用。只观察最终正文看不出动作是否执行，也不能证明撤权有效。

把所有应用放到同一个类路径会掩盖传递依赖。[应用父项目](../../examples/quickstarts/pom.xml)独立导入 BOM，按直接依赖组合拆分，子模块限制可用的仓库内依赖。单项运行只对选中模块绑定入口。构建和仓库外消费时核对 `dependency:tree -Dscope=runtime`，在临时副本添加 `nonchain-testkit` 后应被 Enforcer 拒绝。

工作流的同名节点可以反复执行，局部跨度编号和模型提供的工具 ID 也会复用。[应用层关联](../../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/ApplicationTrace.java)在节点内捕获 `WorkflowTrace.current()` 的运行 ID、步号，按已认证的会话键取回父子 Trace，用 `ChildLink` 的父运行、步号和工具位置定位委派。导出时用所属运行 ID 限定跨度编号，只保留需要的结构字段。只核对祖先类型会漏掉误挂同一步其他工具的错误，须根据实际委派位置独立取得工具跨度编号，与子运行根的父编号比较。[组合测试](../../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/WorkflowAgentTraceTest.java)覆盖同名节点、并行执行、兄弟工具位置和关闭录制。

## 多用户验收与故障时序

[多用户验收](../../examples/integration-tests/README.md)同时运行同名会话，逐条核对实际进入模型的消息、工具访问的宿主资源、授权正文与元数据。只看最终回答容易漏掉临时上下文和已结束的子任务。让两位用户的四个读操作在同一屏障等待，前后比较同一对象。对两个后台目标交换提交顺序，把执行位置限制为一个，等到两个任务都已登记、仅首个模型开始，才允许它返回。用[隔离测试](../../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/PersonalAgentIsolationTest.java)验证资料继承与执行顺序无关。

模型回答后才发生版本冲突时，向流式订阅者发送过正文也不能表示写入成功。[存储测试](../../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/PersonalAgentStorageTest.java)在 `ModelFinished` 的 `STOP` 分支通过另一个连接提交，再检查唯一终态、竞争方历史、已完成的工具回执和偏好来源。监听器异常会被隔离，须在回调外验证写入版本与次数。重开存储时保留同一数据库和认证归属，不能只检查进程内缓存。

区分隐藏候选、撤销具体任务和拒绝结果交付。例如直接隐藏目标可能只覆盖 `TOOL_NOT_AVAILABLE`。保留发现能力，按 `childRunId()` 撤权，分别核对排队者零调用、已完成草稿未进入父运行。[执行控制测试](../../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/PersonalAgentControlsTest.java)还在下一步复用同一工具调用编号和参数，重新提交上一次的批准。仅重复完成同一个 `CompletableFuture` 无法验证下一次审批是否独立。

## 旧记录核验和接入示例

[0.x 导入演示](../../docs/migrations/upgrade-1.0.md#验证旧消息导入)只处理已由宿主独立核验的导出批次。把缺失的 `llmVisible` 当作真，或从导入的 JSON 自行生成核验依据，都会让不可见内容进入新会话。应将来源、目标四项归属、每条原始记录、位置和可见性决定逐一比对，无法确认就整批隔离。提交前构造完整 `Transcript` 校验工具组，向未使用的目标只执行一次 `append(key, 0, entries)`。预期回执为版本一，冲突或结果不明时先对账，不能重放历史调用。

只在转换后检查字段类型可能放过损坏数据。举例来说，Jackson 可以把数字 `1e400` 重编码成字符串 `"Infinity"`。在第一次解析后就验证正文、工具名、参数和两端 ID 的原始节点是文本。用[导入测试](../../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/LegacyDataMigrationTest.java)确认数字使整批零写入，同时接受原本就是文本的 `"Infinity"`。生产编解码器仍拒绝无版本旧消息。

核对使用说明时，同时检查接口默认方法、框架基类和实际调用入口。例如 `ChatModel.prepare` 默认只解析选项和能力，`AbstractChatModel` 还检查取消与工具配对。不要从 `start` 推断模型采用流式传输。用[通道组合测试](../../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/AgentOutputChannelsTest.java)核对 `run` 和 `start` 各自的四种监听组合。Trace 默认关闭，受信诊断可能收到原始异常，不能直接写入公开日志。用[提交测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/SessionCommitTest.java)核对普通与私密运行的差异。

## 根构建和公开类型

根工程与应用跳过安装和发布。只有 [BOM](../../nonchain-bom/pom.xml) 统一管理库版本。父 POM 中额外的 `dependencyManagement` 会被 BOM 继承，单看 BOM 源文件会漏检。示例必须从父工程一直核对到五组子模块，遗漏任意一组都会让根构建静默少跑测试。用项目属性设置跳过安装与部署，禁止用插件中的 `skip` 另行覆盖。反例见[继承与聚合检查](../../scripts/test_verify_modules.py)。

[模块检查](../../scripts/verify-modules.py)同时检查 POM、Java 21 类文件和公开签名。例如 `rag` 经 `model` 间接得到 `core`，仍不能在生产代码中直接引用 `core.RunId`。`model` 可在内部用 Jackson 解析，但若返回 `List<JsonFactory>`，就会强迫使用方依赖实现类型。对外使用模型协议类型，SDK 客户端注入限定在对应适配器。改动依赖时对照[检查模块边界](../../docs/overview/module-boundaries-1.0.md#检查模块边界)，核对允许关系与实际产物。

## 本地发行与独立消费

父 POM、BOM 与库必须能安装到本地，所有模块默认跳过远程部署。核对 Maven 生效的继承配置。例如在父 POM 设置 `maven.install.skip=true` 会让仓库内构建通过，却使仓库外应用无法解析 BOM 的父工程。应只在根聚合工程和示例跳过安装。用[继承检查](../../scripts/test_verify_modules.py)核对版本、安装与部署开关。

按[发行说明](../../docs/overview/release-1.0.md#从源码重建)从干净源码生成附件。只校验文件名会放过同名旧包。[打包脚本](../../scripts/package-release.py)逐项比对主 JAR 和编译输出、源码附件和源文件、Javadoc 和生成页面，并核对内嵌 POM。使用同一工具链在两个独立目录构建，比较安装文件、ZIP 和内外两层摘要。同版本输出不同时停止，不覆盖已有发行物。反例见[缺件、错配与重试测试](../../scripts/test_package_release.py)。

用已安装过同版本的开发仓库试跑，会掩盖分发包漏装父 POM 或库的问题。解压至新目录，为独立应用指定 `mvn -Dmaven.repo.local="$repo" clean verify`，核对运行时类的来源。离线复验时，补充缓存只提供第三方依赖和插件，不能含 `io/github/nondirectional`。在副本中移去父 POM、BOM 或必需库，应能观察到解析失败。

## 构建与消费验证

```sh
mvn -f nonchain-parent/pom.xml clean verify
mvn -Pcoverage clean verify
python3 scripts/verify-modules.py
python3 scripts/test_verify_modules.py
```

修改依赖或版本时再按[独立应用说明](../../examples/model-only/README.md#在仓库外使用)验证本地安装与仓库外消费。应用不继承库的父 POM，导入 BOM 后声明无版本的 `nonchain-model`。多模块项目在仓库内编译成功，仍可能漏装消费方需要的父 POM 或 BOM。

核对 `dependency:tree -Dscope=runtime`。仓库内只允许 `model → core`，不能通过传递依赖引入 Agent、适配器或测试库。新增外部运行库时评估其用途和传递依赖，保留消费应用的 Maven Enforcer 检查。

Maven 可以从传递依赖中找到类，单看 POM 会漏掉源码对下层类型的直接引用。例如 Testkit 调用 `request.cancellation().throwIfCancelled()` 时会直接引用 core 的类型。改用 `request.throwIfCancelled()` 保持同样的实时检查。改动模块边界后也要检查编译产物。

```sh
jdeps -s -cp nonchain-model/target/classes:nonchain-core/target/classes nonchain-testkit/target/classes
```

上述命令应只列出 `java.base` 和模型模块。用[离线脚本](../../nonchain-testkit/README.md)编写上层测试时，每次分发占用一步。等待调用结束后再断言事件顺序、工具调用次数以及脚本是否用完。
