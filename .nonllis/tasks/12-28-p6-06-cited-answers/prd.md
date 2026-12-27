# P6-06 带可回查引用的 RAG 问答

Tier: large

## Goal

让应用按目标示例 10 导入 UTF-8 文档、去重、召回与重排后回答“访客在哪里登记？”，并用原始版本和片段序号回查“访客须在前台登记”。授权范围内没有可用候选时返回 `NO_MATCH`，回答模型零调用。

## Requirements

- 按 `docs/overview/refactor-1.0.md:63,233–243`、`docs/examples/target-api-1.0.md:218–245` 与 `docs/overview/module-boundaries-1.0.md:24,55,69,111` 实现 `RagPipeline` 与不可变问答结果。`nonchain-rag` 只依赖模型契约。文档处理、HTTP 适配器都留在应用侧。
- `retriever`、`candidateCount`、`reranker` 和 `topK` 按目标调用。`answer(model, question)` 自动混合检索，`answerQuery(model, query)` 支持带文本的预设限制或纯 BM25，拒绝无问题的纯向量。沿用 P6-04 的窗口和 Java 端融合。读取时只能传入本次授权的最终片段，将回答上下文与实际 `ChunkRef` 配对。来源来自应用掌握的原始命中，不能采信模型返回的身份、文档或版本。
- 问题和正文仅通过私密请求交给支持该能力的回答模型，资料作为不可信的用户内容。正文观察器、错误诊断与调试字符串不应泄漏资料。区分无命中、空白回答、截断、模型与检索故障。
- 通过模块测试、可直接运行的文档示例及应用级回环 HTTP 测试核对真实请求和定位。更新路线图与目标示例说明。独立发布的十个应用和数据库集成保留给后续条目。CSV 中本步无待迁移行。

## Acceptance Criteria

- [x] 目标 API 可编译并运行。重复导入条数不变。回答“在前台登记”，引用能回查 `handbook`、`v1`、第 0 段原文。
- [x] 候选、最终窗口分开控制。最终来源按实际提供给模型的顺序返回，保留同文不同位置与版本，模型无法指定引用。并发请求来源互不串用。
- [x] 仅其他租户或其他知识库有命中、空索引、请求排除当前库或重排得到空集合时返回 `NO_MATCH`，正文为空字符串，来源为空列表，回答模型零调用。故障不降级成无命中。
- [x] 请求不携带租户、知识库、文档标识、属性、向量、未选内容或工具。回环端点验证私密输入、回答与失败路径。模块只直接引用 model，仓库外 BOM 应用可运行文档示例。
- [x] 模块和完整构建、迁移、文档验证与独立评审通过。

## Plan

根目录执行，`rag` 代表 `mvn -o -B -ntp -f nonchain-parent/pom.xml -pl :nonchain-rag -am -Dsurefire.failIfNoSpecifiedTests=false`，`app` 改用 `-pl :integration-tests`。

1. 25 分钟。先写结果与窗口用例，补 `RagAnswer` 和流水线。`rag -Dtest=RagAnswerTest,RagPipelineTest test`。
2. 35 分钟。私密模型边界、失败、并发测试及实现。`rag -Dtest=RagPrivacyTest,RagConcurrencyTest,RagPipelineTest test`、`rag clean verify`。
3. 40 分钟。应用测试与文档示例，验证重复导入、真实请求、可回查来源与无命中路径。`app -Dtest=CitedAnswerTest test`、`app clean verify`。
4. 40 分钟。父工程与 JDK 11/17/21 根 `mvn -o clean verify`，专项重复与并发压力、BOM 独立消费、`javac --release 21 -Xlint:all -Werror`、`jdeps`、路线图、迁移与 `git diff --check`。独立评审后判断规范，复验和独立复审后提交归档。
