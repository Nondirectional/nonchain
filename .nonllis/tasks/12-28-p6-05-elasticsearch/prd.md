# P6-05 Elasticsearch 入库、检索与范围过滤

Tier: large

## Goal

应用能够在授权范围内把完整版本写入真实 Elasticsearch，按向量、BM25 或两路混合检索片段，在排名之前落实查询限制。其他租户和知识库中的内容不能进入结果、评分服务或成功遥测。

## Requirements

- 对照 `docs/overview/refactor-1.0.md:62,123,127,233–243`、`docs/overview/module-boundaries-1.0.md:55,59,69,111,115`、`docs/overview/test-migration-1.0.csv` 的 57 行 P6-05 记录与 `chain/src/main/java/com/non/chain/knowledge/{MetadataFilter,SearchRequest}.java`。在 `nonchain-rag` 补上查询构造、模式、范围和元数据过滤，保持 `index.retriever().retrieve(question, options)` 自动向量化并混合查询。
- `integrations/nonchain-elasticsearch` 只直接依赖 rag 和适配器自己的 HTTP、JSON 设施。使用 JDK HttpClient 与 Jackson。宿主提供固定端点、索引、维度与范围。支持显式创建索引、条件写、读回、相邻片段、向量/BM25/混合召回，用 rag 执行客户端融合。避免泄漏端点凭据、原文和查询。
- 对照 `chain-elasticsearch/src/main/java/com/non/chain/knowledge/elasticsearch/{ElasticsearchKnowledgeStore,HybridRetriever,ElasticsearchSearchSupport}.java`。以整版原子写入，按完整引用回传命中。过滤在每一路排名和截断前生效。明确区分零命中、后端故障、超时和不完整响应。
- 提供可复验的离线单元测试和本机临时容器集成测试脚本。验证 Elasticsearch 9.5.5，无需第三方分词插件。更新模块说明、迁移核对与路线图。不碰用户已有容器、索引或数据。问答和 JDBC 属后续任务。

## Acceptance Criteria

- [x] 文本、向量或二者并用得到正确模式。非法空查询和向量、不可变条件、范围交集及元数据比较、集合、存在性和复合逻辑有明确回归。
- [x] 真实实例中同版本可幂等重试和并发提交、不同版本互不影响，原文、向量、顺序和标量字段可回查。重复导入不增加命中，跨租户与跨知识库查询不越权。
- [x] 向量、BM25、混合在真实后端返回正确窗口和来源。过滤先于截断，其他知识库独有的匹配得到空结果，评分零调用。异常、超时和部分结果不伪装成空响应。
- [x] 57 项迁移逐项核对。模块说明可执行，仓库外独立消费，字节码无跨层依赖。
- [x] 模块验证、父工程、根工程、真实服务、文档与独立评审均通过。

## Plan

根目录执行。`rag` 表示 `mvn -o -B -ntp -f nonchain-parent/pom.xml -pl :nonchain-rag -am -Dsurefire.failIfNoSpecifiedTests=false`，`es` 改用 `-pl :nonchain-elasticsearch`。先测试，分片实现与复验。

1. 30 分钟。元数据表达式、不可变条件和本地匹配。`rag -Dtest=MetadataFilterTest test`。
2. 40 分钟。查询选择、范围条件、内存后端和重排前复核。`rag -Dtest=RetrievalModeTest,QuerySelectionTest,QueryIsolationTest,RetrieverTest test`、`rag clean verify`。
3. 40 分钟。ES 传输、版本化编码、索引映射与原子写读。`es -Dtest=ElasticsearchStorageTest test` 与临时实例读写。
4. 45 分钟。查询 DSL、分路窗口、异常和完整性检查。`es -Dtest=ElasticsearchRecallTest test`、`es clean verify`。
5. 45 分钟。`bash integrations/nonchain-elasticsearch/test-elasticsearch.sh` 使用独立回环端口运行 `ElasticsearchIT`，核对真实服务、迁移、依赖、使用说明和链接。
6. 40 分钟。父工程和 JDK 11/17/21 根 `mvn -o clean verify`、专项重复、旧用例、真实存储复验、BOM 消费、`javac --release 21 -Xlint:all -Werror`、`jdeps` 与 `git diff --check`。独立评审后判断规范，再复查和独立复审，提交归档。
