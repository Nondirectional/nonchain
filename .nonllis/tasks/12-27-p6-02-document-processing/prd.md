# P6-02 文档解析、OCR、清洗与切分

Tier: large

## Goal

从真实样例和 UTF-8 字节生成保留正文顺序、来源和定位信息的片段，让应用能独立使用文档模块并按需组合模型。

## Requirements

- 按 `docs/overview/refactor-1.0.md:59,229–234`、`docs/examples/target-api-1.0.md:218–241`、`docs/overview/module-boundaries-1.0.md:24,53,69,91,111`，实现 `nonchain-document`。仓库内生产依赖仅 core，格式库按需选用。实现 `TextParser.utf8().parse(bytes)`、`cleanText()` 和 `TextSplitter.paragraphs()`。本期不做索引、检索、外部模型或发布，不改 0.x。
- 迁移 `chain/src/main/java/com/non/chain/document/ParsedDocument.java:10–79`、`DocumentSource.java:15–78`、`OcrEngine.java:15–27`、`chain/src/main/java/com/non/chain/knowledge/TextChunk.java:10–87` 等来源、位置、元素、元数据及片段契约。保留正文、标题、表格、代码、图片和空文档边界。
- 对照 `chain-document/src/main/java/com/non/chain/document` 下 `txt/TxtDocumentReader.java:28–71`、`html/HtmlDocumentReader.java:44–185`、`markdown/MarkdownDocumentReader.java:41–168`、`docx/DocxDocumentReader.java:37–194` 与 `pdf/PdfDocumentReader.java:85–192,202–262,270–383`。校验扫描件判定、可插拔 OCR 和 Tesseract、RapidOCR 接入。用 `chain-example/src/main/resources/document` 里 7 个原件验证。
- 迁移同目录 `cleaner/CleanerPipeline.java:10–54` 与各清洗策略、`splitter/RecursiveCharacterSplitter.java:41–278`、`HeaderDocumentSplitter.java:35–180` 和 `CompositeDocumentSplitter.java:36–76`。基础切分只接受宿主的度量策略。按 `docs/overview/test-migration-1.0.md:54–58` 在 `examples/integration-tests` 组合向量与结构化模型切分，替换旧 `SemanticSplitter.java:42–211` 和 `LlmDocumentSplitter.java:64–271` 的模型依赖。
- 对照 `docs/overview/test-migration-1.0.csv` 中分配给 P6-02 的 104 行逐条检查，保留 628 个来源键。更新模块使用说明、示例、迁移清单说明、路线图和适用规范。

## Acceptance Criteria

- [x] UTF-8 原文、空白与非法输入符合契约，段落按序定位，图片片段允许空正文。文档、片段及嵌套数据与原始可变输入隔离。
- [x] TXT、HTML、Markdown、DOCX、PDF、图片与扫描 PDF 原件可用。验证嵌套正文、列表、换行、表格和代码的顺序及来源。扫描阈值、无引擎、按页识别、普通文档零 OCR 调用、故障退出均有证据。
- [x] 清洗器按顺序组合，处理空元素、标题、Unicode、控制符、重复、模板、短段、图片和表格，不误删有效内容或丢失位置信息。
- [x] 递归切分、标题与二次切分保留来源、标题路径与连续序号，处理分隔符、重叠、超长原子元素及 Unicode。模型与语义切分只在应用组合，严查结构化输出、重试次数、回退和片段元数据。
- [x] 全部 104 项有旧来源和新版断言。专项、原样例、真实本地 OCR、全量、重复测试、BOM 独立消费、依赖与文档核对和独立只读评审均通过。

## Plan

在仓库根执行。`doc` 代表 `mvn -o -B -ntp -f nonchain-parent/pom.xml -pl :nonchain-document -am -Dsurefire.failIfNoSpecifiedTests=false`，`app` 同命令切换到 `-pl :integration-tests`。每片先补测试或样例检查。

1. 40 分钟。来源、元素、元数据、纯文本、段落与片段。运行 `doc -Dtest=ParsedDocumentTest,ChunkContentTest,TextParserTest test`。
2. 45 分钟。清洗流水线与规则，保留位置及结构。运行 `doc -Dtest='*CleanerTest,*RemoverTest,*NormalizerTest,*MergerTest,*SerializerTest,CleanerPipelineTest' test`。
3. 45 分钟。HTML、Markdown、DOCX 与原件。运行 `doc -Dtest=HtmlDocumentReaderTest,MarkdownDocumentReaderTest,DocxDocumentReaderTest,TextParserTest test`。
4. 45 分钟。PDF、图片、扫描判定与 OCR 回调。运行 `doc -Dtest=PdfDocumentReaderTest,ImageDocumentReaderTest,DocumentSamplesTest test`。
5. 40 分钟。可选本机 OCR 适配，模拟子进程故障、超时与中断，并以原件执行本机识别。运行 `doc -Dtest=OcrEngineTest,DocumentSamplesTest test` 及独立本机引擎探针。
6. 45 分钟。基础切分与元数据传播。运行 `doc -Dtest='*SplitterTest,ChunkContentTest,DocumentSamplesTest' test` 及 `doc clean verify`。
7. 45 分钟。应用内语义和结构化输出切分。运行 `app -Dtest=ModelDocumentSplitterTest,SemanticSplitterTest test` 及 `app clean test`。
8. 40 分钟。文档与逐行核对。运行 `mvn -o -f nonchain-parent/pom.xml clean verify`、根 JDK 11/17/21 `mvn -o clean verify`、旧版专项、`javac --release 21 -Xlint:all -Werror`、`jdeps`、仓库外应用与依赖树、重复测试、`git diff --check`。独立评审通过后判断规范，更新后复验与独立复审，再本地提交归档。
