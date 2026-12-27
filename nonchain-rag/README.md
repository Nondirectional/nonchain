# 版本化文档入库

应用完成[文档解析、清洗和切分](../nonchain-document/README.md)，将有序文本交给 `KnowledgeIndex`。在 Java 21 项目中导入 [BOM](../nonchain-bom/pom.xml) 后声明 `io.github.nondirectional:nonchain-rag`。下例使用 `io.github.nondirectional.nonchain.rag`、`io.github.nondirectional.nonchain.model` 和 `java.util` 包，示例向量只用于演示批处理。

## 重复导入

`Database` 由宿主持有。先用已认证的租户和已授权的知识库打开视图，再把该视图交给索引。每次调用 `new InMemoryKnowledgeStore(scope)` 都创建一个独立的空库。内存库不提供进程重启后的恢复。

```java
var database = new InMemoryKnowledgeStore.Database();
var scope = new KnowledgeScope("acme", "policies");
var store = database.open(scope);
EmbeddingModel embeddings = (texts, token) -> texts.stream()
    .map(text -> Embedding.of(1, text.length())).toList();
var index = KnowledgeIndex.builder().store(store).embeddings(embeddings).batchSize(2).build();

var paragraphs = List.of("访客须在前台登记", "离开时归还证件", "访客须在前台登记");
var refs = index.upsert("handbook", "v1", paragraphs);
var again = index.upsert("handbook", "v1", paragraphs);
var saved = store.find(new DocumentVersion(scope, "handbook", "v1")).orElseThrow();
if (!refs.equals(again) || saved.chunks().size() != 3 || refs.getLast().chunkIndex() != 2) {
    throw new AssertionError();
}
```

引用 `ChunkRef` 由租户、知识库、文档 ID、版本和从 0 开始的片段序号组成。两个位置即使正文相同也各自保留。标题、路径、文档属性都不能扩大访问范围。

## 保留原文位置

需要页码或行号时，用 `upsertEntries` 替代纯文本入口。`IndexEntry` 接收非空白正文和标量字段。字段值支持 `String`、`Boolean`、`Integer`、`Long` 和有限的 `Double`。应用选择要保留的字段，显式转换嵌套的标题路径、提取图片正文或跳过纯图片项。过滤片段后，原始位置可另存为属性。

```java
var store = new InMemoryKnowledgeStore(new KnowledgeScope("acme", "policies"));
var index = KnowledgeIndex.builder().store(store)
    .embeddings((texts, token) -> texts.stream().map(t -> Embedding.of(1, t.length())).toList())
    .build();
var entry = new IndexEntry("访客须在前台登记", Map.of("fileName", "规则.txt", "line", 3));
var ref = index.upsertEntries("handbook", "v2", List.of(entry)).getFirst();
var doc = store.find(ref.document()).orElseThrow();
if (!entry.equals(doc.chunks().get(ref.chunkIndex()).entry())) {
    throw new AssertionError();
}
```

[应用测试](../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/DocumentIngestionTest.java)同时核对清洗后的正文、向量、行号和原始 UTF-16 偏移。

## 写入和重试

- 每批默认最多 32 个文本。模型按输入顺序返回非零向量，模型适配器负责根据厂商的响应下标复原顺序。任一批个数、维度或数值异常，整版都不会提交。相同知识库应沿用相同的向量模型和维度，切换模型时另建知识库重新导入。
- 未写入的空版本返回空引用。已有版本要求正文、顺序和所有字段一致，否则抛出 `VersionConflictException`。更新内容或切分策略时使用新版本。不同版本各自保留。
- 调用方重试相同输入即可核实丢失的提交回执。已提交的普通重试跳过向量化。并发首次导入可能重复计算，存储原子地选出一个完整版本。`KnowledgeStore.putIfAbsent` 返回已提交的整版，`KnowledgeIndex` 对照来源和内容判断是否冲突。
- 索引对每次请求独立取样。多线程共享时，宿主提供的存储和模型也必须支持并发。内存库在同一范围内串行完成提交，向量计算期间不持有写锁。参见[并发测试](src/test/java/io/github/nondirectional/nonchain/rag/ConcurrentIndexTest.java)和[故障重试测试](src/test/java/io/github/nondirectional/nonchain/rag/KnowledgeIndexTest.java)。
