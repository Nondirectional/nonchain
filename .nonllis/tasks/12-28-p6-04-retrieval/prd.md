# P6-04 召回、融合、重排和最终截断

Tier: large

## Goal

用户能控制各路召回数量、交给重排器的候选数量和最终展示数量。初排第四名在重排后可以进入前三，段落身份、文档版本和定位字段在每一步都能回查。

## Requirements

- 按 `docs/overview/refactor-1.0.md:61,123,233–243`、`docs/overview/module-boundaries-1.0.md:55,69,111` 及 `docs/examples/target-api-1.0.md` 场景 10，补齐 `nonchain-rag` 的检索入口、窗口、融合、重排、响应、诊断和上下文扩展。`KnowledgeIndex.retriever()` 复用已绑定的范围和嵌入模型。应用侧用真实适配器与本机 HTTP 测试端点核对重排下标。
- 以 `chain-elasticsearch/src/main/java/com/non/chain/knowledge/elasticsearch/HybridRetriever.java:50–81,139–207`、`ElasticsearchKnowledgeStore.java:116–178` 及 `chain/src/main/java/com/non/chain/knowledge/SearchRequest.java:258–277` 为对照。内存后端提供可离线验证的向量和词项两路召回。先限制各路，再按完整片段引用做客户端融合，保留指定候选窗参与重排，最后按 topK 截断。
- 使用 `nonchain-model/src/main/java/io/github/nondirectional/nonchain/model/RerankModel.java:5–20`。批次下标必须关联原始引用与正文，忽略无效下标，杜绝凭模型输出构造新的来源。响应和诊断不可变，业务诊断与遥测独立授权，不传递查询或原文给诊断接收器。
- 核对 `docs/overview/test-migration-1.0.csv` 中分配给 P6-04 的 76 行，更新说明和可执行示例。生产依赖仅 model。范围外的后端结果必须在发送正文给重排器前拦截。元数据过滤与 Elasticsearch 属 P6-05，问答与引用交付属 P6-06。

## Acceptance Criteria

- [x] 每一路召回窗、融合候选数与最终条数独立可配并校验边界。倒数排名融合、线性融合、权重、同分顺序和完整来源去重均有验证。
- [x] 向量与词项召回在范围内执行。演示初排第 4 名经重排进入前 3 名，另验证 50 条参与后选 5 条。空结果跳过重排，异常与跨范围输入不会泄露到下一阶段。
- [x] 验证本机评分服务的下标映射、字段回传、无效下标和重复正文。可选诊断、独立遥测、上下文扩展及边界标志均有回归。
- [x] 逐项核对 76 行迁移，更新模块文档、目标 API 与路线图。读者可只用 BOM 与 rag 在仓库外运行，字节码依赖符合边界。
- [x] 父工程与根工程、文档、重复验证和独立评审均通过。

## Plan

从根目录执行，`rag` 表示 `mvn -o -B -ntp -f nonchain-parent/pom.xml -pl :nonchain-rag -am -Dsurefire.failIfNoSpecifiedTests=false`，`app` 改用 `-pl :integration-tests`。先测后实现。

1. 30 分钟。片段范围和相邻扩展。`rag -Dtest=ContextExpansionRequestTest,ContextExpansionResultTest test`。
2. 40 分钟。窗口、融合与重排。`rag -Dtest=RetrievalWindowsTest,FusionStrategyTest,RerankerTest test`。
3. 30 分钟。响应、参数和不含正文的诊断。`rag -Dtest=RetrievalDiagnosticsTest,RetrievalResponseTest test`。
4. 45 分钟。内存两路召回、范围核对、重排与截断。`rag -Dtest=RetrieverTest test`、`rag clean verify`。
5. 30 分钟。适配器串联、逐项迁移、示例。`app -Dtest=RerankMappingTest test`、`app clean test`。
6. 40 分钟。父工程和根 JDK 11/17/21 `mvn -o clean verify`、旧版专项和方法核对、重复与边界、`javac --release 21 -Xlint:all -Werror`、`jdeps`、仓库外 BOM、文档和 `git diff --check`。独立评审后核对规范，复验、独立复审，再本地提交和归档。
