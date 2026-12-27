# P6-03 实施前核对

| 依据 | 缺口与选择 | 验证 |
| --- | --- | --- |
| `nonchain-rag/pom.xml:12–20`、`docs/overview/module-boundaries-1.0.md:55,69`、`docs/examples/target-api-1.0.md` 场景 10 | 模块只有 POM。应用负责把文档变成段落，rag 只依赖模型 | 独立消费、字节码依赖与应用串联 |
| `chain/src/main/java/com/non/chain/knowledge/DocumentChunk.java:12–35,114–136`、`SourceDocument.java:9–38` | 缺少租户和版本，序号可空，元数据浅复制。新键显式包含五个维度 | 重复正文、分隔符、版本冲突与两种范围隔离 |
| `chain/src/main/java/com/non/chain/knowledge/KnowledgeStore.java:5–20`、`chain-elasticsearch/src/main/java/com/non/chain/knowledge/elasticsearch/ElasticsearchKnowledgeStore.java:76–106` | 原批量写入在缺少 ID 时逐条生成随机 UUID。重试可能重复，部分成功的记录可残留 | 以整版作为唯一提交单位。并发测试同时进入计算，核对唯一提交及整版快照 |
| `nonchain-model/src/main/java/io/github/nondirectional/nonchain/model/EmbeddingModel.java:8–30`、`Embedding.java:9–35` | 批次按输入顺序，向量不可变且非空、有限。索引还需检查维度、零向量及数量 | 控制多批次、错误与重试，确认全部批次校验前存储零写入 |
| `docs/overview/test-migration-1.0.md` 与 CSV | 无 P6-03 专属旧用例，新增 1.0 测试 | 检查旧来源全集不变，并验证应用端两次写入、坐标及文本 |

## 实施与验收证据

- 在 `nonchain-rag` 先写 `IndexedDocumentTest`、`KnowledgeStoreTest`、`KnowledgeIndexTest` 与 `ConcurrentIndexTest`。每片先验证缺口，再以 PRD 命令检查。来源 6 项、来源与存储 10 项、批次和竞争 11 项通过，`rag clean verify` 的 21 项模块测试均通过。
- `examples/integration-tests` 新增 `DocumentIngestionTest`。先验证缺少依赖时编译不能通过，再加入 test 范围的 rag，2 项通过，`app clean test` 含依赖共 745 项通过。覆盖重复正文、重复入库、清洗前后坐标和向量对应。
- `KnowledgeStore` 明确原子条件写和回执语义。普通提交先查后写，连续重试跳过向量化。并发提交只复用整版赢家，内容差异报版本冲突。输入字段限制为可精确往返的常用标量，已在模块说明中列出。
