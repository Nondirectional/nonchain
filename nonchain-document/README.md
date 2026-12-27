# 文档解析与切分

使用 Java 21，导入 [Nonchain BOM](../nonchain-bom/pom.xml) 后声明 `io.github.nondirectional:nonchain-document`。纯文本只需该模块和传递引入的 `nonchain-core`。以下示例互相独立，放在声明 `throws Exception` 的方法中，导入 `io.github.nondirectional.nonchain.document.*`、`java.util.*`。

## 用段落序号入库

`TextParser.utf8()` 严格解码 UTF-8。空白行分段，段内换行统一为 `\n`，空白文档返回空列表。非法编码抛出 `CharacterCodingException`。`cleanText()` 按顺序投影标题、正文、代码及 Markdown 表格，不包含图片字节。以段落序号定位时，可以把第二步得到的字符串列表交给[场景 10](../docs/examples/target-api-1.0.md#10-文档入库与-rag-问答)的索引。

```java
byte[] bytes = "访客须在前台登记\n\n办公时间为九点至十七点。".getBytes(java.nio.charset.StandardCharsets.UTF_8);
var document = TextParser.utf8().parse(bytes);
List<String> chunks = TextSplitter.paragraphs().split(document.cleanText());
if (chunks.size() != 2 || !chunks.getFirst().equals("访客须在前台登记")) {
    throw new AssertionError("段落顺序错误");
}
```

## 保留来源和位置

需要精确定位时，从 `DocumentSource` 读取文件名和业务字段，直接对元素进行清洗和切分。每次打开来源都得到独立的内存流。宿主控制读取权限、原件大小、页数和并发。元数据支持字符串、布尔值、有限数字、列表和字符串键映射，禁止空值、循环引用和超过 32 层的嵌套。

```java
var source = DocumentSource.of("第一段\n\n第二段文字".getBytes(java.nio.charset.StandardCharsets.UTF_8),
        "guide.txt", Map.of("version", "v1"));
var doc = DocumentReaders.of(TextParser.utf8()).read(source);
var pipeline = CleanerPipeline.of(new UnicodeNormalizer(), new ControlCharacterRemover(),
        new WhitespaceNormalizer());
var split = RecursiveCharacterSplitter.builder().chunkSize(4).chunkOverlap(1).build();
var chunks = split.split(pipeline.clean(doc));
var location = chunks.getLast().metadata();
if (!"guide.txt".equals(location.get("fileName")) || !Integer.valueOf(3).equals(location.get("line"))
        || !Integer.valueOf(2).equals(location.get("chunkIndex"))) {
    throw new AssertionError("片段丢失来源");
}
```

- `page`、`line` 从 1 开始。`charOffset` 是元素起点，`partOffset` 是片段在处理后元素中的起点，均为从 0 开始的 UTF-16 偏移。缺少可靠位置时省略。HTML 和 Markdown 使用源块位置，DOCX 的行是正文块序号，PDF 和 OCR 的行与偏移属于页内提取文本。清洗可能改变长度，不能用两种偏移之和反推原文件的字节位置。
- `chunkIndex` 是最终列表中从 0 开始的序号。来源属性和元素属性同名时，元素优先。文件、格式、坐标、元素和片段序号、标题路径、超长标记由切分器管理。`HeaderDocumentSplitter` 按选定标题级别保存 `headingPath`。`CompositeDocumentSplitter` 保留父级 `parentChunkIndex`，只对正文二次切分。未定位且属性相同的正文可在章节内合并。跨多个元素的片段保留从 0 开始、两端包含的 `firstElementIndex` 和 `lastElementIndex`，后续切分也只标这个范围，省略单元素序号、片内和来源段偏移。
- 默认按 Unicode 码点计量。分隔符按列表优先级匹配字面量，空串表示退到码点。保留分隔符时，窗首空白随能容纳的正文一起交付。整窗只有空白且没有空间放下正文时跳过该窗，不构造空白片段。重叠计入总预算，放不下新内容时放弃重叠。自定义 `ContentMeasure` 应确定且返回非负整数。组合切分通过 `DocumentSplitter.oversized` 查询各级预算，无需调用模型。表格、代码、图片保持完整，单个码点或原子内容超限时标记 `oversized`。图片片段的正文可以为空，通过来源与 `elementIndex` 定位。空表格不产生片段。
- 按需选择清洗步骤。`DuplicateRemover` 在整篇文档中对正文和标题去重，`BoilerplateRemover` 匹配页码或声明，`ShortFragmentMerger` 只合并同页且元数据一致的短正文。`TableSerializer` 会把表格转换为可切分正文。`ImageStrategyCleaner` 可显式移除图片。要保留结构时可直接跳过这两步。

## 可选格式与本机 OCR

只实例化应用需要的读取器。通过 `DocumentReaders.of(...)` 注册多个读取器时，按声明顺序选择首个匹配扩展名的读取器。下表列出可选依赖的验证版本，由使用方显式引入。

| 原件 | 读取器 | 依赖和行为 |
| --- | --- | --- |
| HTML | `HtmlDocumentReader` | `org.jsoup:jsoup:1.22.2`，跳过脚本和样式，按正文顺序处理嵌套结构 |
| Markdown | `MarkdownDocumentReader` | `org.commonmark:commonmark:0.29.0`，处理列表、引用、标题、软硬换行和代码块 |
| DOCX | `DocxDocumentReader` | `org.apache.poi:poi-ooxml:5.5.1`，顺序读取正文段落、内容控件文字、段内嵌图与表格，第一行作表头。表内图片跟在表格后，保留表所在的正文块序号。兼容分支按声明顺序选择满足命名空间要求的首项，否则读取备用内容 |
| PDF | `PdfDocumentReader` | `org.apache.pdfbox:pdfbox:3.0.8`，先按页提取文字和图片。页内先列文字，再列图片 |
| PNG、JPEG | `ImageDocumentReader` | JDK ImageIO，保留原图，接入 OCR 后追加识别文本 |

PDF 的默认判定条件为平均每页少于 50 个 UTF-16 单元，或至少一半页面有单张图覆盖页面面积的 30% 以上。零页文档不触发 OCR。无引擎时保留稀疏文本和图片。配置引擎后，扫描文档默认以 300 DPI 逐页识别，用识别文字替换原始提取结果。可在构造时调整 DPI 和阈值。独立图片、PDF 嵌图和页面渲染分别限制为 3200 万像素。应用仍需按文档总量控制资源。

宿主可以直接实现 `OcrEngine`。空白页返回空字符串，处理错误抛出 `IOException`。引擎返回 `null` 或某页失败时，调用中止。内置进程适配器要求预装可信本机程序，图片以临时 PNG 交付，结束后删除。标准输出限 1 MiB UTF-8，诊断不进入正文。超时默认两分钟，可在构造时配置。

- `TesseractOcrEngine` 默认使用 `tesseract` 和 `chi_sim`，可指定可执行文件、语言包目录、组合语言及页面分割模式。
- `RapidOcrEngine` 默认使用 `python3 -I` 和 0.5 置信阈值。请指定已安装 RapidOCR、推理运行时和本地模型的 Python 解释器。每次识别启动独立进程，长文档可自行接入常驻引擎。

[原件验证](src/test/java/io/github/nondirectional/nonchain/document/DocumentSamplesTest.java)使用项目自带的七份样例。模型辅助切分由应用组合。参考[语义切分](../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/SemanticSplitter.java)和[结构化模型切分](../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/ModelDocumentSplitter.java)。后者只接受完整结构化结果，对格式或字段错误最多重试两次，然后按原文切分。输入能定位到单个元素时，模型生成的正文以及从生成正文再次切出的片段均只标识原元素内的来源段 `segmentOffset`，不能当作对应位置的原文引用。取消与服务错误直接向上抛出。
