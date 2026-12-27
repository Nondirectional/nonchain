# Elasticsearch 读写与检索

Java 21 应用导入 [Nonchain BOM](../../nonchain-bom/pom.xml) 后声明 `io.github.nondirectional:nonchain-elasticsearch`。模块传递引入 [RAG](../../nonchain-rag/README.md)。已用 Elasticsearch 9.5.5 单节点验证，使用标准分析器，无需第三方分词插件。

## 一个授权范围

以下代码使用 `io.github.nondirectional.nonchain.elasticsearch`、`io.github.nondirectional.nonchain.rag`、`io.github.nondirectional.nonchain.model` 和 `java.util` 包。示例向量只演示调用，生产读写应使用相同模型和维度。示例默认离线构造配置。运行时可把空白测试节点的 HTTP(S) 源地址作为首个参数，会创建索引并保留示例数据。

```java
var scope = new KnowledgeScope("acme", "policies");
var endpoint = java.net.URI.create(args.length == 0 ? "http://127.0.0.1:9200" : args[0]);
try (var store = ElasticsearchKnowledgeStore.builder().endpoint(endpoint)
        .index("handbook-v1").scope(scope).dimensions(2).build()) {
    var index = KnowledgeIndex.builder().store(store)
        .embeddings((texts, token) -> texts.stream().map(t -> Embedding.of(1, t.length())).toList())
        .build();
    var query = SearchQuery.builder().text("登记")
        .metadataFilter(MetadataFilter.condition("page", MetadataFilter.Operator.EQ, 3)).build();
    if (args.length > 0) {
        store.createIndex();
        var refs = index.upsertEntries("guide", "1", List.of(
            new IndexEntry("访客在前台登记", Map.of("page", 3))));
        var hits = index.retriever().search(query).results();
        if (hits.size() != 1 || !hits.getFirst().ref().equals(refs.getFirst())) throw new AssertionError();
    }
}
```

- 由宿主认证并确定租户和知识库。为每个授权范围建立一个固定视图并复用，完成后关闭。端点只接受源地址，索引为单个小写物理索引，禁止通配符。部署时使用 HTTPS，通过 `authorization(value)` 显式提供完整授权头。单次 HTTP 请求默认超时 30 秒，覆盖响应头和完整正文，可用 `timeout(Duration)` 修改。用 `ElasticsearchException.reason()` 区分超时、传输异常、HTTP 状态错误和无效响应。超时后服务端仍可能已提交，按原键和内容重试。
- 用建库权限只调用一次 `createIndex()`。已存在同名索引会报错。运行期使用按索引限制的读写权限，避免自动创建与映射不符的索引。存储以每个完整文档版本作为一个根文档，首次写入采用 `_create` 和立即刷新。冲突后回读同一版本，`KnowledgeIndex` 核对原文、顺序和字段。回执丢失时重试相同输入。`find` 和 `expand` 只能读取当前范围中的指定版本。
- 片段和字段分别用两层 `nested`。带点的字段名按普通键处理。文本和数字不会隐式转换成另一种类型。关键字值的 UTF-8 上限为 32766 字节。为保证已写内容可解码，每段正文最多 2000 万个 UTF-16 代码单元，建议使用远小于此上限的片段。整版连同所有片段和字段须符合节点的请求体、嵌套对象和向量维度限制。超出时应在入库前按业务拆分文档。

## 查询与部署边界

`retrieve` 自动生成查询向量并混合检索，`search` 可[指定输入和附加限制](../../nonchain-rag/README.md#选择检索方式和范围)。每路在服务端按租户、知识库和查询条件过滤。BM25 使用 `match`，词频统计受所在分片其他数据影响。需要独立统计或物理隔离时，每个范围用独立索引和凭据。向量路用 `script_score` 逐条计算余弦相似度加 1，保留原向量供回读，评分向量用双精度求模后归一化。向量路没有最低分限制，只要有符合条件的片段就可能命中。

每路取最佳片段得分最高的前 N 个版本，每版最多取 N 段，客户端按分值降序、版本标识和片段序号升序取全局前 N 段。N 最大为 1000，响应最多含 N² 段。建议从小窗口起步，并按数据量评估精确扫描、存储和刷新开销。集群须允许脚本评分和相应的范围查询。混合检索发出两次独立请求，期间新增的版本可能只被其中一路看到。Java 客户端负责融合、重排和最终截断。超时、分片异常、响应不全、越界来源及任一路故障会终止检索，完整的零命中才返回空列表。

## 实例验证

在仓库根目录运行 `bash integrations/nonchain-elasticsearch/test-elasticsearch.sh`。需要 Docker 的本机 Unix 套接字、curl、JDK 21 和 Maven。脚本拒绝 TCP 和 SSH 上下文，使用随机回环端口，启动独立的 9.5.5 测试容器，运行 [ElasticsearchIT](src/test/java/io/github/nondirectional/nonchain/elasticsearch/ElasticsearchIT.java) 后自动回收。离线运行时在脚本命令后加 `-o`，先缓存 Maven 依赖和 `docker.elastic.co/elasticsearch/elasticsearch:9.5.5` 镜像。常规 `mvn verify` 用回环 HTTP 覆盖错误处理和请求结构，无需 Docker。
