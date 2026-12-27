# 选择解析器和 OCR

`DocumentReaders.of(...)` 按注册顺序选择首个匹配扩展名的读取器。应用负责读取权限、大小限制、页数和并发。直接引入 `nonchain-document` 即可使用 UTF-8 文本和 JDK 图片读取。其他格式需要在消费项目中显式声明相应的可选依赖。

| 原件 | 读取器 | 使用条件 |
| --- | --- | --- |
| TXT、TEXT | `TextParser.utf8()` | 严格 UTF-8，错误编码抛出 `CharacterCodingException` |
| HTML | `HtmlDocumentReader` | 引入 jsoup，跳过脚本和样式 |
| Markdown | `MarkdownDocumentReader` | 引入 CommonMark，保留标题和代码块，提取引用与列表内的段落正文，不保存嵌套结构 |
| DOCX | `DocxDocumentReader` | 引入 POI OOXML，按顺序读取段落、图片、表格等正文块 |
| PDF | `PdfDocumentReader` | 引入 PDFBox，每页先提取文字，再列出图片 |
| PNG、JPEG | `ImageDocumentReader` | 通过 ImageIO 读取，接入识别引擎后追加识别文本 |

[可选依赖版本与限制](../../nonchain-document/README.md#可选格式与本机-ocr)列出了经过验证的 Maven 坐标。只实例化已准备好相应依赖的读取器。

## 识别扫描件

PDF 读取器根据每页平均文字量和图像覆盖情况识别扫描文档。没有 OCR 引擎时保留可提取的文字和图片。有引擎时默认以 300 DPI 逐页识别扫描文档，并用识别结果替换原提取内容。配置资源上限时也要考虑整份文档的页数和渲染开销。

`OcrEngine` 对空白页返回空字符串，处理失败时抛出 `IOException`。本机适配器可选择 `TesseractOcrEngine` 或 `RapidOcrEngine`，先准备可信的可执行程序、语言包或模型。不要以空页掩盖识别错误。

[原件测试](../../nonchain-document/src/test/java/io/github/nondirectional/nonchain/document/DocumentSamplesTest.java)覆盖七份样本。下一步在[文档模型](model.md)核对来源坐标，再决定清洗策略。
