# P6-06 调研

| 证据 | 实施选择 | 验证 |
| --- | --- | --- |
| `docs/examples/target-api-1.0.md:218–245` 和 `docs/overview/module-boundaries-1.0.md:24,55,69` | 示例 10 只添加 document 和 rag，应用连接输入、向量和聊天服务 | BOM 样例独立运行及应用级文档解析 |
| `nonchain-rag/src/main/java/io/github/nondirectional/nonchain/rag/Retriever.java:23–95`、`RetrievalWindows.java:3–16` | 已在 Java 客户端完成授权、融合、重排和最终截断，复用原始最终命中 | 同正文不同来源、首轮第 4 名提升、空结果与无模型发送 |
| `nonchain-model/src/main/java/io/github/nondirectional/nonchain/model/ModelResponse.java:33–48`、`ModelRequest.java:56–79`、`ChatModel.java:17–50` | 采用多角色的 `generate`，显式标记私密并要求完整结束，拒绝空白文本 | 私密能力、异常、空白和截断 |
| `providers/nonchain-openai/src/main/java/io/github/nondirectional/nonchain/openai/OpenAICompatibleModel.java:57–107`、`examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/ChatEndpoint.java:20–92` | 端点可检查真实 HTTP 报文，私密请求禁用内容观察器 | 成功与 401 回显路径，不读取外部凭据 |

## 实施与验收证据

第一片 `RagAnswerTest,RagPipelineTest` 的 10 项通过。第二片 `RagPrivacyTest,RagConcurrencyTest,RagPipelineTest` 的 16 项验证私密能力的两处声明、准备后的输入、非正常结束与取消、多个并发问答。补充用例复现重排期间范围改变且重排返回空列表时误报无命中。将范围复核放到重排之后、结束统计之前，再跑 RAG 模块全部 140 项通过。范围变更时不交付答案。

第三片 `CitedAnswerTest` 的 3 项回环 HTTP 验证通过。成功回答来自 `handbook`、`v1`、第 0 段。重复导入条数不变，正文回查一致，评分后未保留的内容没有发送。其他知识库有匹配且当前库为空，或当前库仅含无关词项并使用纯 BM25 时网络请求均为零。401 回显响应未进入观察器或公开异常。应用和上游干净构建共 870 项通过。

首轮验证记录对应修复前的用例数。独立评审后以两个独立调用复现了空白和截断都只报告 `RESPONSE`、模型默认输出 512 却超过实时上限 64 仍发送的问题。改用 `RagException.reason()` 返回固定原因，分别验证 `EMPTY_ANSWER`、`TRUNCATED`、过滤、工具调用、未知停止与无效响应。重新按配置和实时两份能力解析默认值，准备前上限不足或准备期间收窄都零发送，上限恰为 512 时发送一次。准备期间模型名称改变也会终止。修复后的隐私、并发和流水线验证共 18 项通过。
