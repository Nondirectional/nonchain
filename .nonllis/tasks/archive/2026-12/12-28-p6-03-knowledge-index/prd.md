# P6-03 版本化文档入库与批量向量化

Tier: large

## Goal

应用在已授权的租户和知识库范围内，把有序段落一次性写成可追溯的版本。重试、并发导入和向量化异常都不能产生重复或半份数据。

## Requirements

- 按 `docs/overview/refactor-1.0.md:60,123,233`、`docs/examples/target-api-1.0.md` 场景 10 和 `docs/overview/module-boundaries-1.0.md:55,69,111,115` 实现 `nonchain-rag` 的 `KnowledgeIndex.builder().embeddings(...).store(...).build()` 与 `upsert(documentId, version, List<String>)`，只依赖 model。应用组合新增到 `examples/integration-tests`。
- 以 `chain/src/main/java/com/non/chain/knowledge/DocumentChunk.java:12–136`、`KnowledgeStore.java:5–20`、`chain-elasticsearch/src/main/java/com/non/chain/knowledge/elasticsearch/ElasticsearchKnowledgeStore.java:76–106` 为对照。来源键包含租户、知识库、文档 ID、版本与从 0 开始的片段序号。用结构化键，允许不同位置的正文相同，验证租户与知识库隔离。
- 复用 `nonchain-model/src/main/java/io/github/nondirectional/nonchain/model/EmbeddingModel.java:8–30` 的批量接口。检查请求快照、批次顺序、响应个数、维度和向量有效性，全部成功后再一次写入存储。提供原子提交和并发去重的内存实现。相同版本不同内容明确拒绝。
- 覆盖 `nonchain-document` 的 UTF-8 解析、清洗、切分到写入，并保留宿主提供的定位字段。更新模块说明、目标示例、路线图与相关规范。CSV 没有分配给本阶段的方法，保持原 628 项来源。检索、融合、重排、Elasticsearch 和带引用问答在 P6-04 至 P6-06，不改旧模块。

## Acceptance Criteria

- [x] 建模可追溯的片段与整版快照。非法或空白字段、负位置、错序、来源混杂及不适合余弦的向量均拒绝。输入、输出集合不可变。
- [x] 样例两次入库只保留一份。批次限额、响应大小与顺序、跨批维度、缺项、异常和写入故障均有断言，异常后可重试。普通重试跳过重复向量化。
- [x] 并发相同导入唯一落库，同版本内容冲突可识别。不同租户、知识库、文档、版本和片段不互相覆盖，重复文本可按位置区分。
- [x] 验证应用的原文、清洗、向量与来源完整对应，未携带文档、Agent、SDK 或测试工具运行依赖。独立应用能仅用 BOM 与 rag 消费。
- [x] 专项、重复、全量、文档、依赖与独立只读评审均通过。

## Plan

从仓库根执行，`rag` 表示 `mvn -o -B -ntp -f nonchain-parent/pom.xml -pl :nonchain-rag -am -Dsurefire.failIfNoSpecifiedTests=false`，`app` 切换到 `-pl :integration-tests`。先测后实现。

1. 35 分钟。来源、单条和整版契约。`rag -Dtest=IndexedDocumentTest test`。
2. 40 分钟。范围绑定、内存原子提交和冲突。`rag -Dtest=KnowledgeStoreTest,IndexedDocumentTest test`。
3. 40 分钟。批量向量化、错误路径、幂等及并发。`rag -Dtest=KnowledgeIndexTest,ConcurrentIndexTest test`、`rag clean verify`。
4. 30 分钟。跨模块串联与文档。`app -Dtest=DocumentIngestionTest test`、`app clean test`。
5. 40 分钟。父工程与根 JDK 11/17/21 `mvn -o clean verify`，重复测试、仓库外 BOM 消费、`javac --release 21 -Xlint:all -Werror`、`jdeps`、链接与迁移核对、`git diff --check`。独立只读评审通过后判断规范，更新后复验及独立复审，再本地提交归档。
