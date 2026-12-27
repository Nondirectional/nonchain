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

## 选择检索方式和范围

用 `search` 传入已经准备好的查询。只有文本时走 BM25，只有向量时走 KNN，二者都有时才融合。此入口不会调用向量模型。提供向量时，调用方应选择与入库相同的模型。重排需要查询文本。

```java
var scope = new KnowledgeScope("acme", "policies");
var index = KnowledgeIndex.builder().store(new InMemoryKnowledgeStore(scope))
    .embeddings((texts, token) -> texts.stream().map(t -> Embedding.of(1, 0)).toList())
    .build();
var refs = index.upsertEntries("guide", "1", List.of(
    new IndexEntry("访客在前台登记", Map.of("page", 2)),
    new IndexEntry("访客须佩戴证件", Map.of("page", 3))));
var filter = MetadataFilter.condition("page", MetadataFilter.Operator.GTE, 3);
var query = SearchQuery.builder().text("访客").knowledgeBaseIds(List.of("policies"))
    .documentIds(List.of("guide")).chunkIds(List.of(refs.getLast().id()))
    .metadataFilter(filter).build();
var matches = index.retriever().search(query).results();
if (matches.size() != 1 || !refs.getLast().equals(matches.getFirst().ref())) throw new AssertionError();
```

查询的知识库、文档、片段列表各自取并集，列表之间以及与宿主授权、字段条件之间取交集。空列表只清除这一项附加限制。`ChunkRef.id()` 绑定范围、文档、版本和位置。文档 ID 可匹配多个版本。只有授权的存储视图能访问相应的片段。

`MetadataFilter.condition(key, operator, value)` 支持 `EQ`、`NE`、`GT`、`GTE`、`LT`、`LTE`、`IN` 和 `EXISTS`。集合使用非空的 `List`，存在判断的值传 `null`。缺失的字段满足 `NE`。数字按各自十进制字符串的数值比较，字符串按 UTF-8 无符号字节排序，布尔值只参与相等、非等、存在和集合判断。用 `and(list)`、`or(list)` 和 `not(filter)` 组合，最多 32 层、1024 项，集合按元素计数，组合节点也计数。与[Elasticsearch 适配器](../integrations/nonchain-elasticsearch/README.md)共享这套查询语义。

## 带来源的问答

以下示例在本地用确定的答案演示数据流。替换为实际的 `ChatModel` 时，选择允许处理问题和资料、声明 `PRIVATE_CONTEXT` 的模型。`answer` 自动执行混合检索，`answerQuery` 直接使用带文本的 `SearchQuery`，适合纯 BM25 或显式限制来源。纯向量查询缺少给回答模型的问题，不能用于 `answerQuery`。

```java
var store = new InMemoryKnowledgeStore(new KnowledgeScope("acme", "rules"));
var index = KnowledgeIndex.builder().store(store)
    .embeddings((texts, token) -> texts.stream().map(t -> Embedding.of(1, 0)).toList())
    .build();
var paragraphs = List.of("访客须在前台登记", "离开时归还证件");
var refs = index.upsert("handbook", "v1", paragraphs);
if (!refs.equals(index.upsert("handbook", "v1", paragraphs))) throw new AssertionError();

var reranker = Reranker.of((question, candidates, limit) ->
    List.of(new RerankModel.Score(candidates.indexOf(paragraphs.getFirst()), 1.0)));
var rag = RagPipeline.builder().retriever(index.retriever())
    .candidateCount(10).reranker(reranker).topK(3).build();
var config = new ModelConfig("offline",
    ModelCapabilities.unknown(ModelCapabilities.Feature.PRIVATE_CONTEXT));
var model = new AbstractChatModel(config) {
    @Override
    protected ModelResponse doGenerate(ModelRequest request) {
        return ModelResponse.text("在前台登记");
    }
};
var answer = rag.answer(model, "访客在哪里登记？");
if (answer.status() != RagAnswer.Status.ANSWERED) throw new AssertionError();
var ref = answer.sources().getFirst();
var document = store.find(ref.document()).orElseThrow();
System.out.println(answer.text());
System.out.println(ref.documentId() + " " + ref.version() + " #" + ref.chunkIndex());
System.out.println(document.chunks().get(ref.chunkIndex()).entry().text());

var absent = rag.answerQuery(model, SearchQuery.builder().text("报销").build());
if (absent.status() != RagAnswer.Status.NO_MATCH || !absent.text().isEmpty()
        || !absent.sources().isEmpty()) throw new AssertionError();
```

示例会打印“在前台登记”、`handbook v1 #0` 和“访客须在前台登记”。[应用测试](../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/CitedAnswerTest.java)从 UTF-8 文档开始，用回环端点核对实际模型请求和来源。

- 默认每路召回 50 条、最多重排 10 条、最终最多 3 条。`candidateCount` 超过 50 时，未显式指定的召回窗口会同步放大。用 `vectorWindow`、`keywordWindow` 分别指定窗口，二者都要能容纳候选。`fusion` 设置客户端融合策略。
- `sources()` 按顺序列出实际提供给模型的全部参考片段。身份、文档名、版本号、属性和向量不作为附加字段发给回答模型。正文原样发送，其中仍可能包含敏感内容或伪指令。系统提示要求只把片段当作资料，应用仍需核对答案。模型生成的文字不能修改引用，引用也不能逐句证明答案。
- 检索或重排后没有可用候选时，返回 `NO_MATCH`、空字符串和空列表，回答模型零调用。向量路即使词项不匹配仍可能返回邻居。要求词项命中时可显式选择纯文本查询，需要相关度门槛时由评分服务筛除不相关的候选。
- 回答请求只有一条固定系统消息、逐段的用户资料和最后的问题，不启用工具。模型的配置和实时声明都须支持私密请求并容纳默认输出上限。准备前后检查两份声明，模型名、请求角色、内容、顺序和生效的默认值必须保持一致。适配器仍负责履行私密发送契约。宿主应限制数据量，并确保实际模型窗口足够。
- 调用方参数有误时直接抛出参数异常。用 `RagException.reason()` 区分检索故障 `RETRIEVAL` 和生成故障 `GENERATION`，不回显提供方异常。空白答复为 `EMPTY_ANSWER`，长度截断为 `TRUNCATED`。过滤、工具请求、其他停止和无效响应分别报告 `CONTENT_FILTER`、`TOOL_CALLS`、`OTHER_STOP`、`INVALID_RESPONSE`。取消仍以 `CancellationException` 通知。
