# 版本化索引与幂等写入

直接引入 `nonchain-rag`。先由宿主认证租户、确定知识库，再给这个范围打开存储。`KnowledgeIndex` 负责向量化、写入和重试核验。以下内存示例用合成向量验证同一版本重复导入。

```java
import io.github.nondirectional.nonchain.model.Embedding;
import io.github.nondirectional.nonchain.rag.*;
import java.util.List;

public final class VersionedIndex {
    public static void main(String[] args) {
        var scope = new KnowledgeScope("acme", "policies");
        var store = new InMemoryKnowledgeStore(scope);
        var index = KnowledgeIndex.builder().store(store)
                .embeddings((texts, token) -> texts.stream()
                        .map(t -> Embedding.of(1, t.length())).toList())
                .build();
        var paragraphs = List.of("前台登记", "离开时归还证件");
        var refs = index.upsert("handbook", "v1", paragraphs);
        var again = index.upsert("handbook", "v1", paragraphs);
        var saved = store.find(new DocumentVersion(scope, "handbook", "v1")).orElseThrow();
        System.out.println(refs.equals(again) + " " + saved.chunks().size());
    }
}
```

输出 `true 2`。两个不同位置有相同正文时，仍是两个片段。新建一个 `InMemoryKnowledgeStore(scope)` 会得到另一个空库。要共享同一内存数据库，保留同一 `InMemoryKnowledgeStore.Database` 对象并按范围 `open`。跨进程持久化可使用 [Elasticsearch](../elasticsearch/store.md)。

## 何时更换版本

- 同一范围、文档和版本下，正文、顺序和字段都相同时，可核实丢失的写入回执。并发首次提交可能重复计算向量，存储只提交一份完整版本。
- 输入变化但仍用同一版本时，`KnowledgeIndex` 抛出 `VersionConflictException`。修改原文、切分结果或索引字段后创建新版本。切换向量模型时另建索引并重新向量化。
- 需要页码等字段时改用 `upsertEntries` 和 `IndexEntry`，挑选查询或定位所需的标量属性。空白正文和维度异常应在写入前处理。详见[来源位置](../../nonchain-rag/README.md#保留原文位置)。

## 查询和引用

`index.retriever().retrieve(question, options)` 自动生成查询向量并执行混合检索。`search(query)` 使用应用提供的文本或向量。可用[元数据过滤](metadata-filter.md)限制来源。`ChunkRef` 包含租户、知识库、文档 ID、版本和片段序号。按完整引用取回原文，展示前重新确认权限。

[问答示例](../examples/target-api-1.0.md#10-文档入库与-rag-问答)演示 `ANSWERED` 与 `NO_MATCH`。引用标识实际提供给模型的上下文。需要证明某句话时还应核对对应原文。
