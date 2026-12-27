# 在授权范围内过滤片段

`nonchain-rag` 的 `MetadataFilter` 在 `IndexEntry` 的标量属性上判断条件。宿主先将存储绑定到获准的 `KnowledgeScope`。查询中的知识库、文档和片段 ID 列表只能进一步缩小范围。

## 例子

以下条件要求部门是运营，且页码不小于 3。

```java
import io.github.nondirectional.nonchain.rag.MetadataFilter;
import java.util.List;
import java.util.Map;

public final class GuideFilter {
    public static void main(String[] args) {
        var filter = MetadataFilter.and(List.of(
                MetadataFilter.condition("team", MetadataFilter.Operator.EQ, "运营"),
                MetadataFilter.condition("page", MetadataFilter.Operator.GTE, 3)));
        boolean number = filter.test(Map.of("team", "运营", "page", 3));
        boolean text = filter.test(Map.of("team", "运营", "page", "3"));
        System.out.println(number + " " + text);
    }
}
```

输出 `true false`。将同一个过滤器交给 `SearchQuery.builder().text("登记").metadataFilter(filter).build()` 即可用于检索。参见[完整查询示例](../../nonchain-rag/README.md#选择检索方式和范围)。

## 易混淆的条件

- `EQ`、`NE`、`GT`、`GTE`、`LT`、`LTE` 按值类型比较。数字按十进制表示比较，字符串按无符号 UTF-8 字节序比较。布尔值不能用于大小排序。
- `IN` 要求非空列表，`EXISTS` 的值传 `null`。字段不存在时 `NE` 仍可成立。若业务要求字段必须存在，请再用 `and` 加上 `EXISTS`。
- `and`、`or` 接收条件列表，`not` 接受一个条件。整棵树最多 32 层、1024 项，集合按元素计数，组合节点也计数。
- 同一 ID 列表中的值取并集，不同列表和元数据条件取交集。空列表会移除该项附加约束。用户没有任何获准范围时，宿主应直接拒绝请求。
