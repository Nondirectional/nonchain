# 使用 Elasticsearch 作为检索后端

直接声明 `nonchain-elasticsearch`，由适配器引入 `nonchain-rag`。应用先验证租户和知识库，再为这个 `KnowledgeScope` 建立固定的 `ElasticsearchKnowledgeStore` 视图。库内通过 JDK HTTP 客户端通信。完整构造和写入示例见[一个授权范围](../../integrations/nonchain-elasticsearch/README.md#一个授权范围)。

## 准备索引

1. 使用源地址、单个小写物理索引名、已授权范围和向量维度构造存储。配置真实服务时使用 HTTPS，由宿主提供受限凭据，不在 URL 放置凭据。
2. 在空白的新索引上单独执行 `createIndex()`，同名索引已存在时停止并检查映射。运行期读写使用更窄的权限。
3. 用 `KnowledgeIndex.upsertEntries` 提交完整版本。适配器按文档版本写入一个根文档，片段和字段使用嵌套映射。请求体、向量维度和嵌套数量必须适合实际节点。
4. 使用 `find` 回读同一范围中的原文与位置。变更后使用新版本。超时后写入可能已经完成，按原来源与内容核对，避免另造一个版本。

## 选择检索方式

`search(query)` 根据已提供的文本和向量选择 [BM25](bm25.md)、向量或[混合检索](hybrid-retrieval.md)。`retrieve` 会调用应用提供的向量模型。所有路径均先约束范围与查询条件。

超时、传输故障、响应不完整或部分分片失败时停止处理。只有合法的零命中才能作为空结果。默认单次 HTTP 请求超时 30 秒，可通过 `timeout(Duration)` 设置。用 `ElasticsearchException.reason()` 识别故障。所有调用结束后关闭自建存储。

[实例验证](../../integrations/nonchain-elasticsearch/README.md#实例验证)使用临时 Elasticsearch 9.5.5 单节点。已有 0.x 数据时先读[旧索引迁移](../migrations/elasticsearch-only.md)。
