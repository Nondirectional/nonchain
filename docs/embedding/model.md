# 向量模型

`nonchain-model` 的 `EmbeddingModel` 将文本转为向量。单条调用用 `embed`，批量用 `embedAll`。调用方应保留原输入顺序，确保每个位置都有对应的向量，同批维度一致。取消后不要继续发送下一批。

## 本机验证

```sh
mvn -pl :model-only -am clean verify
```

[ModelOnly](../../examples/model-only/src/main/java/io/github/nondirectional/nonchain/examples/ModelOnly.java)按 Unicode 码点数和数字个数构造两维向量。`Java 21` 对应 `[7, 2]`，程序打印 `Model-only: 2 dimensions`。这是一个检查依赖和批次顺序的例子，语义检索需要另外选择合适的模型。

## 从模型响应到索引

1. `Embedding.of` 复制输入，拒绝空向量、无穷大和 NaN。用 `dimensions()` 查询维度。
2. 兼容服务可用 [OpenAICompatibleEmbeddingModel](../../providers/nonchain-openai/README.md#向量和评分)。适配器按响应下标恢复输入顺序，遇到重复、缺失、越界下标或维度冲突时拒绝整批。
3. 把模型标识、版本、维度和文本预处理方式与索引配置一起保存。文档与查询需使用同一向量空间。更换模型时，即使维度相同也需要验证语义兼容性，通常应从原文重建并行索引。

继续阅读[文档切分](../document/splitters.md)和[版本化入库](../knowledge/store.md)。
