# Nonchain 1.0 目标 API 示例

在仓库根目录用 JDK 21 和 Maven 运行。十个入口与[重构路线图](../overview/refactor-1.0.md#p0-的十个目标场景)一一对应。[应用目录](../../examples/quickstarts/README.md)列出了依赖和验证命令。每项均可离线重放，首次构建需准备 Maven 依赖。

01 使用本机临时 HTTP 服务，02–08 和 10 使用宿主提供的确定性模型，09 只依赖工作流。示例使用合成数据，工具不会发出实际邮件。运行时由宿主认证身份并绑定资源。每次运行 Agent 都创建新的 `RunRequest`，关闭应用时释放自建的模型客户端和 `AgentRuntime`。

## 01 最小模型调用

`bash examples/quickstarts/run.sh 01`　[MinimalChat.java](../../examples/quickstarts/openai/src/main/java/io/github/nondirectional/nonchain/examples/openai/MinimalChat.java) · [验收测试](../../examples/quickstarts/openai/src/test/java/io/github/nondirectional/nonchain/examples/openai/OpenAIExamplesTest.java)

- **最小依赖**　`nonchain-openai`，传递引入 `nonchain-model`。
- **宿主输入**　兼容端点 `endpoint` 和 `apiKey`。连接实际服务时，由宿主从密钥配置读取。

临时 HTTP 服务只绑定 `127.0.0.1`。`ask` 展示怎样构建兼容客户端，在取得答案或抛出异常之后关闭自建连接。网络两端都使用合成凭据。

- **预期结果**　`ask` 返回值为 `"4"`。一次请求即可拿到正文，无需 Agent 或会话。
- **失败边界**　端点拒绝凭据时，调用报告认证错误。错误消息中不包含密钥。

## 02 流式多模态对话

`bash examples/quickstarts/run.sh 02`　[ImageStream.java](../../examples/quickstarts/model/src/main/java/io/github/nondirectional/nonchain/examples/model/ImageStream.java) · [验收测试](../../examples/quickstarts/model/src/test/java/io/github/nondirectional/nonchain/examples/model/ModelExamplesTest.java)

- **最小依赖**　`nonchain-model`。
- **宿主输入**　支持图像与流式响应的 `ChatModel model`，以及蓝色方块的 PNG 字节数组 `png`。

`ImageStream.run` 把一张蓝色 PNG 和问题放进同一条用户消息。`Result.parts()` 保存已交付的增量，只有完整返回时 `complete()` 才含有响应。

- **预期结果**　按顺序收到“蓝”和“色”，增量拼接后的文本与 `response.text()` 都是“蓝色”。最终响应报告本次用量，例如输入 72、输出 2 个 Token。提供方未上报时 `usage` 为 `Optional.empty()`。
- **失败边界**　模型不支持图片时，在发送前报告能力不足，回调次数为零。流中断时，已显示的片段只算部分输出。

## 03 强类型结构化输出

`bash examples/quickstarts/run.sh 03`　[StructuredPerson.java](../../examples/quickstarts/model/src/main/java/io/github/nondirectional/nonchain/examples/model/StructuredPerson.java) · [验收测试](../../examples/quickstarts/model/src/test/java/io/github/nondirectional/nonchain/examples/model/ModelExamplesTest.java)

- **最小依赖**　`nonchain-model`。
- **宿主输入**　支持结构化输出的 `ChatModel model`。宿主用 `Person` 声明姓名和年龄。

`extract` 调用 `model.generate("张三今年 28 岁", Person.class)`。用记录声明允许的字段，调用方分别处理两种异常。

- **预期结果**　由记录类型生成 Schema，响应 `{"name":"张三","age":28}` 映射为 `new Person("张三", 28)`。
- **失败边界**　缺少末尾的 `}` 进入解析分支。把 `28` 换成 `"二十八"` 仍是合法 JSON，进入校验分支，字段路径为 `$.age`。两种情况下都不返回残缺的记录。

## 04 单 Agent 工具循环

`bash examples/quickstarts/run.sh 04`　[WeatherLoop.java](../../examples/quickstarts/agent/src/main/java/io/github/nondirectional/nonchain/examples/agent/WeatherLoop.java) · [验收测试](../../examples/quickstarts/agent/src/test/java/io/github/nondirectional/nonchain/examples/agent/ToolExamplesTest.java)

- **最小依赖**　`nonchain-agent`。
- **宿主输入**　支持工具的 `model`、已认证的 `identity` 和只允许查天气的 `policy`。工具用固定气温代替外部服务。

`Tool.define` 将城市参数与天气结果绑定到记录。`RunRequest` 单独接收身份。模型可用三步和一次收尾机会。

- **预期结果**　第一步调用 `weather` 一次并收到杭州 22 ℃ 的结果，第二步回答“杭州现在 22 ℃”。`status()` 为 `COMPLETED`，`steps()` 有两项，模型参数只含 `city`。
- **失败边界**　持续请求工具直至耗尽允许的步骤和收尾机会时，终态为 `STEP_LIMIT_REACHED`。界面按终态判断是否完成，即使 `output()` 已有部分正文。

## 05 并行工具与 Skill

`bash examples/quickstarts/run.sh 05`　[ParallelBrief.java](../../examples/quickstarts/agent/src/main/java/io/github/nondirectional/nonchain/examples/agent/ParallelBrief.java) · [验收测试](../../examples/quickstarts/agent/src/test/java/io/github/nondirectional/nonchain/examples/agent/ToolExamplesTest.java)

- **最小依赖**　`nonchain-agent`。
- **宿主输入**　`model`、`identity`、场景 04 的 `weather`、路况工具 `traffic` 和发信工具 `sendMail`。`policy` 只授权查询天气、路况和激活 `brief`。

`maxParallelTools(2)` 允许天气和路况并行执行。演示用路况的 `ToolFinished` 事件放行天气查询，使两项正常结果按反序完成。

- **预期结果**　模型在一轮中给出四个调用 ID，`a` 查天气、`b` 查路况、`c` 发信、`d` 激活简报。即使 `b` 先于 `a` 完成，也按原顺序逐一回填结果。整组结果齐全后才注入简报指令，下一轮先给出行建议。
- **失败边界**　模型可见的工具列表已隐藏 `sendMail`。应用看到调用 `c` 的 `ToolResult.Denied`，模型只收到公开码 `TOOL_NOT_AVAILABLE`。发信次数为零，其他三项各成功一次。若另行拒绝 `brief`，则不读取或注入其正文。

## 06 共享 Agent 的多用户会话

`bash examples/quickstarts/run.sh 06`　[SharedAssistant.java](../../examples/quickstarts/agent/src/main/java/io/github/nondirectional/nonchain/examples/agent/SharedAssistant.java) · [验收测试](../../examples/quickstarts/agent/src/test/java/io/github/nondirectional/nonchain/examples/agent/ContextExamplesTest.java)

- **最小依赖**　`nonchain-agent`。
- **宿主输入**　同一租户的 `alice` 和 `bob` 共享 `model` 和会话存储 `store`。`preferences` 读取长期偏好，`remember` 经过 `policy` 单独授权后写入偏好。二者按当前身份和 Agent 限定读写范围。应用分别订阅两人的运行事件。

`PersonalContext` 限定偏好键为 `drink`，宿主另行绑定获准写入的内容。三位用户并发保存偏好，`home` 和 `new` 的会话原文相互独立。第四次写入模拟回答后、会话追加前发生版本变化。

- **预期结果**　两个 `home` 可以并发运行，各有运行 ID 和会话版本。切换到 `new` 后，A 召回“绿茶”，B 召回“咖啡”，均不加载 `home` 原文。会话键包含租户、用户、Agent 和会话名，长期偏好只使用前三项。
- **失败边界**　另一租户复用 A 的用户 ID、Agent 和会话名，仍无法读写 A 的偏好或访问其 Trace。必需的会话追加发生版本冲突时，成功事件必须等到提交完成，不能为此重放 `remember`。

## 07 大文件读取与上下文压缩

`bash examples/quickstarts/run.sh 07`　[FileComparison.java](../../examples/quickstarts/agent/src/main/java/io/github/nondirectional/nonchain/examples/agent/FileComparison.java) · [验收测试](../../examples/quickstarts/agent/src/test/java/io/github/nondirectional/nonchain/examples/agent/ContextExamplesTest.java)

- **最小依赖**　`nonchain-agent`。
- **宿主输入**　`model` 窗口为 8,192 Token。宿主提供估算器 `estimator`、摘要器 `summarizer`、仅可读指定文件的 `readFile` 和 `policy`。`key` 是 `identity` 对应的 `reader/files` 会话键，`store` 保存原始交互。

`TokenBudget.reserveOutput` 和 `ContextCompactor.incremental` 同时生效。估算值按演示请求预设，以便重放临界值。生产环境请使用适配实际模型的估算器。

- **预期结果**　预留 1,024 Token 输出，输入上限为 7,168，含消息、可见工具 Schema 和协议开销。两次读取后分别估算为 8,100 和 8,400，压缩后分别为 4,100 和 7,168，均可发送。压缩只改变发给模型的上下文，回答仍遵循“只比较工期”的约束，`Transcript` 保留两次完整调用及结果。
- **失败边界**　第二次摘要失败且保留旧摘要后仍超限时，以 `BUDGET_EXCEEDED` 结束。超限请求发送零次，两个文件仍各读一次。摘要请求本身也要通过预算检查。

## 08 子代理委派与审批

`bash examples/quickstarts/run.sh 08`　[DraftApproval.java](../../examples/quickstarts/agent/src/main/java/io/github/nondirectional/nonchain/examples/agent/DraftApproval.java) · [验收测试](../../examples/quickstarts/agent/src/test/java/io/github/nondirectional/nonchain/examples/agent/ApprovalExampleTest.java)

- **最小依赖**　`nonchain-agent`。
- **宿主输入**　`model`、`identity`、监听器 `events` 和发信工具 `sendMail`。`policy` 允许后台委派给 `writer`，发信权限只授予父任务，且须人工审批。宿主的 `ApprovalHandler.request` 返回 `CompletionStage<ApprovalDecision>`，将审批绑定到运行 ID、原动作和全部参数。

`AgentRuntime.start` 返回 `RunHandle`。应用在收到读取子任务结果的事件时补充要求。`ApprovalRequest` 交给独立的审批渠道，只有宿主能返回该请求自己的决定。示例模拟人工处理，将发信结果写入内存。

- **预期结果**　`writer` 以父子权限的交集起草邮件。等待草稿期间，用户可用 `steer` 向父任务补充要求。发信前 `handle.status()` 为 `WAITING_APPROVAL`，审批渠道仍可操作。示例收到终态事件后调用 `await()` 取得结果。批准原动作并复核权限后发信一次，重复批准也只发一次。
- **失败边界**　子任务排队时撤权则不启动子模型，等待交付时撤权则不交付草稿。拒绝审批、审批期间撤权或在发信前取消均不发信。取消时停止子任务，父任务返回 `CANCELLED`。收件人或正文变化后须重新审批。

## 09 类型安全工作流

`bash examples/quickstarts/run.sh 09`　[IssueReview.java](../../examples/quickstarts/workflow/src/main/java/io/github/nondirectional/nonchain/examples/workflow/IssueReview.java) · [验收测试](../../examples/quickstarts/workflow/src/test/java/io/github/nondirectional/nonchain/examples/workflow/WorkflowExampleTest.java)

- **最小依赖**　`nonchain-workflow`。
- **宿主输入**　待处理的问题数。节点接收并返回不可变的 `Review`，无需模型或 Agent。

`Workflow.<Review>builder()` 声明状态类型。`route` 按处理后的问题数选择下一个节点。当前状态、历史快照和实际执行过的节点由 `WorkflowResult` 分开提供。

- **预期结果**　2 个问题走 `check → hold`，得到“待修复”。0 个问题走 `check → ready`，得到“可发布”。两条路径刚好两步，均正常结束，首个节点的快照仍是“待检查”。参见[可运行示例和快照策略](../../nonchain-workflow/README.md)。
- **失败边界**　输入 `-1` 时可从结果定位运行 ID 和 `check`，后续节点不执行。把上限改为 1 后输入 2，错误指向尚未执行的 `hold`，执行记录只有 `check`。

## 10 文档入库与 RAG 问答

`bash examples/quickstarts/run.sh 10`　[Handbook.java](../../examples/quickstarts/rag/src/main/java/io/github/nondirectional/nonchain/examples/rag/Handbook.java) · [验收测试](../../examples/quickstarts/rag/src/test/java/io/github/nondirectional/nonchain/examples/rag/RagExampleTest.java)

如需从 PDF、DOCX 或图片提取正文，或保留页码和标题层次，参见[文档解析与切分](../../nonchain-document/README.md)。下面使用 UTF-8 的段落序号定位。

[入库示例](../../nonchain-rag/README.md)给出宿主如何绑定范围、设置批次和保留来源位置。同一版本重试直接复用已提交片段，正文、顺序或字段变化时请更新版本。

[检索示例](../../nonchain-rag/README.md#召回融合和重排)展示如何独立配置两路召回窗口。Java 客户端融合后才取重排候选，评分服务只接收问题和候选文本。用 `Reranker.of(scoringModel)` 将响应下标关联回原片段。

见[可运行的问答示例](../../nonchain-rag/README.md#带来源的问答)和[端点测试](../../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/CitedAnswerTest.java)。回答模型须支持 `PRIVATE_CONTEXT`。来源是本次实际提供给模型的完整参考列表。仅需要词项匹配时可调用 `rag.answerQuery(model, SearchQuery.builder().text(question).build())`。

- **最小依赖**　`nonchain-document` 和 `nonchain-rag`。应用把切分后的段落交给索引模块。
- **宿主输入**　UTF-8 文档 `bytes` 的首段是“访客须在前台登记”。宿主将 `store` 限定在本租户的空知识库内，并提供向量模型 `embeddings`、重排器 `reranker` 和回答模型 `model`。

`TextParser` 与 `TextSplitter` 产生 12 段，`KnowledgeIndex` 导入同一版本两次。`RagPipeline` 按最终排序把资料交给回答模型，应用从已授权的视图回查每条引用。

- **预期结果**　片段按文档、版本和从 0 开始的序号定位。两次导入后片段数仍为 `chunks.size()`。授权范围内最多 10 条候选参与重排，再取前 3 条。回答“在前台登记”，首条引用指向 `handbook` 的 `v1` 第 0 段。
- **失败边界**　仅在其他知识库有匹配时，`answer.status()` 为 `NO_MATCH`，正文和来源均为空，回答模型调用零次。
