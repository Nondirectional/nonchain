# 修复 2026-12-28 每日审计确认的 17 项问题

Tier: large

## Goal

修复每日审计确认的 5 项代码问题和 12 项测试问题，使重排、父子运行和 OCR 在异常路径中按既有边界结束，并让测试准确报告回归。

## Requirements

- `CODE-RERANK-BODY-TIMEOUT`（`OpenAICompatibleReranker.java:54–73`、`RerankTransportTest.java`）。沿用 3 分钟请求总预算和 30 秒连接上限，对读完正文设置限时。超时取消请求并返回净化后的 `TRANSPORT`，线程中断也取消请求、恢复中断位并沿用 `CancellationException`。用回环 HTTP 测试接收部分正文后的超时和中断。
- `CODE-AGENT-JOIN-UNBOUNDED-JSON`、`CODE-AGENT-TOOLRESULT-TEXT-DUP`、`CODE-AGENT-STEP-KEY-DUP`（`RunState.java:84–99`、`ContextAssembler.java:17–53`、`StoredJson.java:119–123`、`ToolAction.java:16–22`、`ToolEffect.java:36–38`、`ChildRuns.java:60–77`、`RunTrace.java:31–50`）。单个模型可见的委派值或宿主参考字符串超过现有的 20,000,000 个 UTF-16 代码单元上限时，用固定说明替换整项，保留委派 ID、结果状态、数据位置、同批合法内容和现有授权校验。复用包内模型文本与坐标键转换，保留存储编解码器限制。
- `CODE-DOC-OCR-FINALLY-MASK`（`OcrProcess.java:29–44,80–98`、`OcrEngineTest.java`）。OCR 读取和进程清理均失败时将清理异常附到主异常；单独发生的清理失败仍向调用方报告。用可控进程替身覆盖双重故障。
- `TEST-AGENT-CTX-PRIVATE-CALLBACK`、`TEST-RAG-PIPELINE-SWALLOWED-ASSERT`（`ContextProviderTest.java:548–610`、`RagPipelineTest.java:29–69`）。回调记录实际请求，测试线程断言私有引用确实到达触发失败的阶段，以及评分的 query、候选和窗口来自预期输入。
- `TEST-MODEL-FUTURE-GET-NO-TIMEOUT`、`TEST-AGENT-NO-TIMEOUT-ASYNC`（`ToolParametersTest.java:117–132`、Agent 测试模块）。模型测试使用限时 `get`。Agent 测试模块为没有显式限时的用例统一设置独立测试线程和默认限时，保留用例自己的闩锁限时与显式覆盖。
- `TEST-EXAMPLES-CANCEL-STACKWALKER`（`DelegatedModelCancellationTest.java:81–89,128–132`）。保留真实适配器编码后发送前的阻塞点。验证取消信号能否独立识别该边界。若只能区分模型准备阶段，采用适配器类型和取消检查入口识别传输阶段，移除对内部传输方法名的匹配，并验证移除传输取消检查会使测试失败。
- `TEST-RAG-RERANKER-UNICODE-COVERAGE`、`TEST-WORKFLOW-RECORD-INVARIANTS`、`TEST-MODEL-PREPARE-CAPABILITY-RECHECK`（`Reranker.java:27`、`WorkflowFailure.java`、`WorkflowResult.java`、`WorkflowTrace.java`、模型模块 `OutputShape.java:108–121` 与 `AbstractChatModel.java:29–43`）。补配对与不配对 UTF-16 验证、公开记录不变量、形状深度和节点数上限、准备阶段规范化产生新能力要求时的零分发回归。
- `TEST-RAG-ENUM-ORDER-ASSERT`、`TEST-MODEL-DELTA-TAUTOLOGY`、`TEST-DOC-PDF-SCANNED-DUP`、`TEST-AGENT-COMBO-BOOLEAN-FOLD`（`RetrievalModeTest.java:9–15`、`FusionStrategyTest.java:23`、`ModelDeltaTest.java:51`、`PdfDocumentReaderTest.java:33–50`、`SummaryHandoffTest.java:81–98`、`TokenBudgetGateTest.java:151–168`）。精简声明顺序、字面量拼接和重复空白 PDF 检查。将两组组合测试拆成可单独报告的参数化用例，保留全部组合和原行为断言。
- 范围限报告 17 项已确认发现及相关回归和规范。排除已驳回候选、可选的 `ModelDocumentSplitterTest` 补充、其他进行中的任务、外部服务部署和发行。保持现有公开接口和依赖方向。保留工作区已有的五处改动。

## Acceptance Criteria

- 回环服务发出响应头与首字节后仍阻塞时，重排在预算内报净化后的传输错误，客户端无需等待服务放行即可关闭；中断回归确认取消与中断位。现有状态码、正文解析和排序测试通过。
- 超长委派结果与同批正常结果可进入同一后续父轮，父运行可以完成；超长宿主资料只产生固定占位说明，其他资料、顺序和私密边界得到保留。验证恰好达到限制的内容和持久化验证规则。
- OCR 双重失败保留读取异常及清理异常，正常读取、超时和清理单独失败均有预期结果。
- 在隔离副本中禁用私密引用注入时，对应测试因缺少引用失败。故意修改 RAG 查询时，测试直接报告期望和实际查询。移除适配器发送前取消检查时，取消验收失败。
- 无法结束的 Agent 测试受到模块级默认限时保护；组合用例显示各自输入与具体断言。新增负向用例命中审计列出的构造校验与限额，非法查询和新增未授权能力均为零分发。
- JDK 21 全量覆盖构建、模块边界检查、模块检查器单测和 `git diff --check` 通过。完成独立只读评审，修复发现后复验和复审，再按工作流处理本地提交和收尾。

## Plan

1. 传输与 OCR（35 分钟）。用 `mvn -B -ntp -pl providers/nonchain-openai,nonchain-document -am -Dtest=RerankTransportTest,OcrEngineTest -Dsurefire.failIfNoSpecifiedTests=false test` 验证正文停顿、中断和清理故障。
2. 委派与参考资料（40 分钟）。实现固定占位和包内复用，用 `mvn -B -ntp -pl nonchain-agent -am -Dtest=ContextProviderTest,BackgroundDeliveryTest,DelegationAuthorizationTest,ToolInterceptorsTest,RunTraceTest -Dsurefire.failIfNoSpecifiedTests=false test` 验证通过正常入口交付和既有授权/Trace 行为。
3. 回调、并发限时和组合诊断（40 分钟）。用 `mvn -B -ntp -pl nonchain-agent,nonchain-rag,nonchain-model -am -Dtest=ContextProviderTest,RagPipelineTest,ToolParametersTest,SummaryHandoffTest,TokenBudgetGateTest,RunHandleTest -Dsurefire.failIfNoSpecifiedTests=false test` 验证。对回调回归在隔离副本重跑报告中的两项变异。
4. 委派取消信号、负向覆盖和测试精简（45 分钟）。使用 `mvn -B -ntp -pl examples/integration-tests,nonchain-workflow,nonchain-rag,nonchain-document -am -Dtest=DelegatedModelCancellationTest,WorkflowFailureTest,WorkflowTraceTest,RerankerTest,RetrievalModeTest,FusionStrategyTest,ChatModelTest,StructuredOutputTest,ModelDeltaTest,PdfDocumentReaderTest -Dsurefire.failIfNoSpecifiedTests=false test` 验证。在隔离副本禁用发送前取消检查复验。
5. 运行 `mvn -B -ntp -Pcoverage clean verify`、`python3 scripts/verify-modules.py`、`python3 scripts/test_verify_modules.py`、`git diff --check`，核对范围并交独立评审（30 分钟）。
