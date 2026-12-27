# 每次模型分发的预算依据

- `docs/overview/refactor-1.0.md:45,149,219-221` 要求按实际模型、窗口、预留输出、规范化消息、授权工具和协议开销计算。窗口未知、估算不可靠或超限时零发送。目标 API 见 `docs/examples/target-api-1.0.md:142-165`。示例预留 1024，在 8192 的窗口中恰好 7168 可发。
- 迁移表 P4-05 第 36、91-94、96-98、359-367、407、412-413、594-595 行共 22 项。见 `chain/src/test/java/com/non/chain/agent/AgentTokenBudgetTest.java:30-286`。除上限和失败路径外，覆盖特殊词元字面量、权限变化后重复计量、Skill、收尾指令和完整工具输出。第 95 行 P4-03 的场景需在此补充工具执行导致第二次估算从 1 增至 91、超过可用输入 90 时的实际停止验证。
- `chain/pom.xml:28-32` 现有 Jtokkit 1.1.0。估算器类型和请求计量协议可由模型层提供，分发预算由 Agent 执行，按 `docs/overview/module-boundaries-1.0.md:26,54-63` 将 Jtokkit 适配器限制在 integrations/nonchain-jtokkit，不能反向依赖 Agent。真实供应商和估算器联合测试只放 examples/integration-tests。
- `chain/src/main/java/com/non/chain/agent/DefaultRequestTokenEstimator.java:16-80` 旧通用估算包含请求、分段、流式、函数、角色与工具协议，图片须专用规则。 `chain/src/test/java/com/non/chain/agent/AgentTokenBudgetTest.java:91-137` 明确拒绝非正预留、未知窗口、估算负值或异常和默认不可计量的类型，允许专用估算器承接图片。
- 现有 1.0 ChatModel.prepare 的契约是返回真实可见输入，AbstractChatModel.normalizeMessages 要求幂等。StepExecutor 在准备前后都读取模型配置和公开能力，任一声明更严格时按更严格的限制检查。估算器也可能运行宿主代码，估算之后还需复查取消、Skill 和最终预算依据。ModelConfig 默认输出属于会话复用的共享配置，请求上的预留上限不能写回默认值。
- `chain/src/test/java/com/non/chain/provider/AbstractOpenAILLMAgentRequestTest.java:107-199` 使用本地测试服务检测同步和流式单次输出上限与私密输入，验证普通调用不受影响。当前适配器只需对计量能力明确声明，不能依赖供应商 SDK 子类。
- `docs/tool/run-context-authorization.md:135-142` 表明实际发送的输出上限取既有上限和预留中的较小者，同时可用输入按预留保守扣减。字面量使用 Jtokkit 的 countTokensOrdinary，旧实现见 `chain/src/main/java/com/non/chain/memory/JtokkitTokenizer.java:25-62`。
- 旧版 `AgentTokenBudgetTest.java:30-88` 对超限请求还要求模型开始事件为零，恰达上限则正常交付授权输出。现有 `nonchain-agent` 的 `RunEventsTest` 和 `SkillAuthorizationTest` 对不设预算的模型准备和开始事件顺序有要求，应保留。事件监听器可能改变授权，需要在预算通过且事件交付后再核对当前输入。
- 已核对本机 1.1.0 源码。`ModelType.fromName` 支持显式模型名，包含 gpt-4 与 gpt-4o，`EncodingType.fromName` 可精确选择编码。普通资料使用 countTokensOrdinary，按模型查不到时拒绝估算，不做未经授权的编码回退。
- 第 36 行原来以整体异常报告并行拦截器失败，1.0 按 P3-03 转成逐调用的固定失败码。第 92 行原用同一 AgentEvent 订阅增量和进度，现改为显式的文本和思考接收器。第 412 行共享默认上限不可变，错误值在构造 ModelConfig 时拒绝，私密请求阻止原始观察但仍允许显式授权的输出。三项须调整迁移分类并保留其余断言。第 97 行的普通无副作用处理器执行时撤销后续发现权限，本次已完成的回执保持原样。
- 初审复现两条边界。请求准备前后所见配置均为 gpt-4，只有估算中额外一次读取返回 gpt-4o 时，原实现会将 573 低估为 421，恰好落在错误的允许范围。估算协议改为传递绑定的不可变配置，内置估算按快照选择编码，集成测试在同步和流式下都验证估算过程中零次读取活动配置、零发送。模型仍交给受信估算器用于识别适配器。
- 公开窗口 100、配置窗口未知或等于预留 20 时，原实现中断于计算窗口，错误地保留了公开值。预算路径先写入双方窗口交集，再校验预留，交换配置和公开声明的位置时结果、Trace 和失败码都要一致。
- 二次边界检查用独立线程阻塞授权查询，把默认窗口 100 降为 60，或撤回私密输入能力。原代码在准备和分发前均可能交付已经过期的输入，同步与流式四种组合均复现。新增 TokenBudgetGateTest 在准备、估算、发布开始事件和发送前分别阻塞，交换变化的配置与实时声明，验证受影响阶段及之后的调用均为零。模型服务端仍须保证实际调用与获准声明保持一致，多个独立的远程授权服务不提供跨服务事务。
- 配额为零或读取会话出错时可能不会进入预检。初始元数据只观察两处窗口的交集，不做预算准入、估算或发送，保留配额耗尽或读取错误原有语义。
- 第三轮边界检查复现无预算误拦截。授权回调阻塞时仅将公开窗口从 100 放宽到 200，原补丁会在 Skill 已激活时错误中断。无预算时改用新声明验证当前实际需要的能力，私密能力撤回仍须阻止移交。启用预算的分发继续绑定全部计量依据。
- 本机 Jtokkit 1.1.0 源码 GptBytePairEncoding.java:93-110,146-149 使用 int 累加。计数模式不保存词元，负数溢出时返回空列表长度。用 r50k_base 实测两个 UTF-16 单元的片段（U+4F80、U+E040）各取 3 个 Token，重复 357,913,942 次的正确总数为 2,147,483,652，旧适配器实际返回 0。分词前按每个 UTF-16 单元最多三个字节、一个字节最多一个 Token 限制单段大小，对非空文本额外拒绝零值、负数和不可能的计数。常规测试以小内存覆盖极值，独立进程使用真实大文本验证同步和流式均零发送。
- 接续初审发现，为检测策略阻塞期间的模型收窄而追加的最后一次能力读取，也会跨过撤权。用 TokenBudgetGateTest.theLastModelReadCannotHandOffARevokedSkill 在第二次能力读取阻塞时撤回发现或执行授权，原实现 24 种组合全部复现。改为在最后一次能力读取前后复核权限。此检查覆盖准备、交给估算器、发布开始事件和实际发送的边界。多个独立服务没有原子快照，受理请求时的配置和授权仍由宿主与实际服务保证。
