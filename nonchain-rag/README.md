# 文档入库与检索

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

## 召回、融合和重排

`index.retriever().retrieve(question, options)` 将问题向量化一次，在同一授权范围执行两路召回。默认向量和词项各取 50 条，融合后保留 10 条，最终取 3 条。每路窗口必须能容纳候选数，候选数至少为最终条数。所有上限均须为正，命中不足时按实际数量返回。

下面让初排第四名进入前三。模型返回的是本次评分批次的下标，`Reranker` 用它找回原文和引用。可用兼容端点的评分模型替换示例中的函数。

```java
var store = new InMemoryKnowledgeStore(new KnowledgeScope("acme", "policies"));
var index = KnowledgeIndex.builder().store(store)
    .embeddings((texts, token) -> texts.stream().map(t -> Embedding.of(1, 0)).toList())
    .build();
var refs = index.upsert("rules", "v1", List.of("policy 1", "policy 2", "policy 3", "policy 4"));
var ranker = Reranker.of((query, texts, n) -> {
    if (texts.size() != 4) throw new AssertionError();
    return List.of(new RerankModel.Score(3, 1.0), new RerankModel.Score(0, 0.9),
        new RerankModel.Score(1, 0.8), new RerankModel.Score(2, 0.7));
});
var options = RetrievalOptions.builder()
    .windows(new RetrievalWindows(8, 6, 4, 3))
    .reranker(ranker).diagnostics(true).build();
var response = index.retriever().retrieve("policy", options);
var best = response.results().getFirst().ref();
if (!best.equals(refs.get(3)) || response.results().size() != 3) throw new AssertionError();
var neighbors = store.expand(new ContextExpansionRequest(best, 1, 1));
if (neighbors.chunks().size() != 2 || neighbors.hasNext()) throw new AssertionError();
```

- 内存库对同一份完整版本快照做精确余弦和 BM25 扫描，适合小数据集。汉字按单字，其他字母和数字按连续片段分词并转为小写。输入模型的向量须同维、非零。向量召回始终按相似度取近邻，即使没有相同词项也可能命中。
- Java 客户端在截取窗口前检查两路完整响应。单路重复引用、同一引用对应不同正文或属性、超出授权范围时均停止检索，跳过重排和成功遥测。合法结果在客户端融合。`Fusion.defaults()` 对每一路从 1 开始的排名计算 `权重 / (60 + 排名)` 后求和。`new Fusion(FusionStrategy.LINEAR, 2, 1)` 分别赋予向量与词项 2 和 1 的权重。每路按最小、最大分数归一化到 0 到 1，同分的一路计 1。权重须为正且总和有限。用 `RetrievalOptions.builder().fusion(...)` 选择策略。
- 以完整 `ChunkRef` 合并，同分时按首次出现顺序，词项路在先。只在融合后取候选。重排保留服务返回的顺序，跳过越界或重复下标，未返回的下标不补齐。最后才取 `topK`。无候选时跳过评分，后端异常直接报告给调用方。参见[排序测试](src/test/java/io/github/nondirectional/nonchain/rag/RetrieverTest.java)与[HTTP 下标映射](../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/RerankMappingTest.java)。
- 业务响应默认只有排序结果，`diagnostics(true)` 附加耗时、配置上限、实际数量、融合位置和固定的路径名称。`trace(consumer)` 独立接收同类统计，接收器的非致命异常不改变结果，虚拟机错误和线程终止继续传播。两者均不发送查询、片段属性或正文。向量模型和评分服务会收到业务文本，宿主应选择已获相应数据使用权限的端点。
- `store.expand` 只在原范围、文档和版本内取相邻段落。请求中的两个数字分别是中心前、后的段数。传入第四个参数 `false` 可排除中心。中心必须存在。实际结果按原序返回，前后标志指窗口外是否还有片段。
