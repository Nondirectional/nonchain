# 文档模型和来源位置

使用 `nonchain-document`。需要页码、行号或文件版本时，从 `DocumentSource` 读取原件并保留元素。只想按段落处理纯文本时，也可以直接调用 `TextParser.utf8().parse(bytes)`。

## 读取、清洗和切分

```java
import io.github.nondirectional.nonchain.document.*;
import java.nio.charset.StandardCharsets;
import java.util.Map;

public final class ReadGuide {
    public static void main(String[] args) throws Exception {
        var source = DocumentSource.of("前台登记\n\n离开时归还证件".getBytes(StandardCharsets.UTF_8),
                "guide.txt", Map.of("version", "v1"));
        var document = DocumentReaders.of(TextParser.utf8()).read(source);
        var clean = CleanerPipeline.of(new WhitespaceNormalizer()).clean(document);
        var splitter = RecursiveCharacterSplitter.builder().chunkSize(32).chunkOverlap(0).build();
        var last = splitter.split(clean).getLast().metadata();
        System.out.println(last.get("fileName") + " " + last.get("line") + " " + last.get("chunkIndex"));
    }
}
```

输出 `guide.txt 3 1`。第二个段落从第三行开始，片段序号从 0 开始。元数据的 `version` 由应用提供。写入检索库时还需要给出明确的文档 ID 和版本。

## 分清坐标

| 字段 | 含义 |
| --- | --- |
| `page`、`line` | 从 1 开始。DOCX 的行指正文块序号，PDF 和 OCR 使用页内提取文本 |
| `charOffset` | 元素在来源文本中的起点，按 UTF-16 单元从 0 开始 |
| `partOffset` | 片段在处理后元素内的起点。清洗改变长度后，两个偏移相加不能得到原文件字节位置 |
| `elementIndex`、`chunkIndex` | 元素或输出片段的定位序号。跨元素时保留起止元素范围 |

`ParsedDocument.elements()` 保留标题、段落、表格、代码与图片。`cleanText()` 用于文本投影，不携带图片字节。后续如需精确定位，请先确定保留的字段再做[清洗](cleaners.md)和[切分](splitters.md)。
