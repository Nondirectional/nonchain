# P6-02 实施前核对

| 依据 | 已有行为及缺口 | 验收路径 |
| --- | --- | --- |
| `nonchain-document/pom.xml:12–20`、`docs/overview/module-boundaries-1.0.md:53,69,91,111` | 1.0 模块只有 POM，内部仅依赖 core。旧文档依赖 chain，连带模型、分词与检索 | 模块引入可选格式依赖，纯文本应用只声明 document。检查运行时树、产物及公开签名 |
| `chain/src/main/java/com/non/chain/document/DocumentSource.java:15–78`、`ParsedDocument.java:10–79`、`chain/src/main/java/com/non/chain/knowledge/TextChunk.java:12–87` | 原来源包装一次性流，文档和片段的元数据浅拷贝。空白输入与图片正文有不同规则 | 修改原字节及嵌套元数据，重复读取，检查来源、正文与序号 |
| `chain-document/src/main/java/com/non/chain/document` 下 `txt/TxtDocumentReader.java:28–71`、`markdown/MarkdownDocumentReader.java:41–88`、`html/HtmlDocumentReader.java:44–168`、`docx/DocxDocumentReader.java:37–110` | 旧 TXT 以固定增量估算行号，Markdown 嵌套子节点共用行号。HTML 与 Markdown 已有正文顺序回归 | 保留原场景，检查多个空行、换行、列表、引用、表格、标题和位置 |
| 同目录 `pdf/PdfDocumentReader.java:124–190,270–383`、`chain/src/main/java/com/non/chain/document/TesseractOCREngine.java:45–95`、`RapidOCREngine.java:29–80` | 两种阈值判断扫描件，按需调用 OCR。旧外部进程未限制等待时间，错误折叠为空字符串 | 本机临时目录隔离安装 Tesseract 和 RapidOCR，均已从 sample.png 读到相同编号。重跑模块真实进程和模拟超时、中断、退出 |
| 同目录 `cleaner/CleanerPipeline.java:10–54`、`splitter/RecursiveCharacterSplitter.java:131–266`、`CompositeDocumentSplitter.java:36–76` | 规则按顺序组合，旧切分会按 UTF-16 单元拆开补充字符，普通文本片段可能只有序号 | 对照旧断言并核对 Unicode、分隔符、度量、重叠、父级来源和标题路径 |
| 同目录 `splitter/LlmDocumentSplitter.java:64–271`、`SemanticSplitter.java:42–211`、`docs/overview/test-migration-1.0.csv:575–587,592–593` | 15 项模型测试转到应用层。第 580 行要求夹带文字视为解析错误 | 使用脚本化模型、已知向量与真实解析逻辑，验证调用数、提示词、回退及错误边界 |
| `docs/overview/test-migration-1.0.csv` 所有 P6-02 行、`chain-example/src/main/resources/document` | 104 项共 19 个目标测试类。原样例有 7 个，含普通 PDF 和 16 页扫描 PDF | 对照来源与目标测试报告，逐个核对样例与旧基线字节一致，验证原件可读及位置可追溯 |

保留其他任务、原有规范索引和 `.openidea/`，不把临时安装的程序或运行输出提交到仓库。

## 逐项迁移

按 CSV 行号对照原方法。目标方法由本地和隔离的 JDK 21 报告共同核对。

| 行 | 目标测试 | 行为 |
| --- | --- | --- |
| 176 | `ParsedDocumentTest#fromText_blankText_returnsEmptyDocument` | 保留行为。验证纯文本、空文本和非法输入的解析边界 |
| 177 | `ParsedDocumentTest#fromText_nonBlankText_createsSingleTextElement` | 保留行为。验证纯文本、空文本和非法输入的解析边界 |
| 178 | `ParsedDocumentTest#fromText_null_throwsException` | 保留行为。验证纯文本、空文本和非法输入的解析边界 |
| 351 | `ChunkContentTest#imageChunk_allowsEmptyContent` | 保留行为。区分纯文本与图片片段，保留空内容边界 |
| 352 | `ChunkContentTest#textChunk_blankContent_throwsException` | 保留行为。区分纯文本与图片片段，保留空内容边界 |
| 495 | `BoilerplateRemoverTest#pageNumberChinese_removed` | 保留行为。去除页码、版权等模板文字，保留正常内容和非文本元素 |
| 496 | `BoilerplateRemoverTest#pageNumberEnglish_removed` | 保留行为。去除页码、版权等模板文字，保留正常内容和非文本元素 |
| 497 | `BoilerplateRemoverTest#pageSlashFormat_removed` | 保留行为。去除页码、版权等模板文字，保留正常内容和非文本元素 |
| 498 | `BoilerplateRemoverTest#copyright_removed` | 保留行为。去除页码、版权等模板文字，保留正常内容和非文本元素 |
| 499 | `BoilerplateRemoverTest#copyrightSymbol_removed` | 保留行为。去除页码、版权等模板文字，保留正常内容和非文本元素 |
| 500 | `BoilerplateRemoverTest#confidential_removed` | 保留行为。去除页码、版权等模板文字，保留正常内容和非文本元素 |
| 501 | `BoilerplateRemoverTest#normalText_kept` | 保留行为。去除页码、版权等模板文字，保留正常内容和非文本元素 |
| 502 | `BoilerplateRemoverTest#headingBoilerplate_removed` | 保留行为。去除页码、版权等模板文字，保留正常内容和非文本元素 |
| 503 | `BoilerplateRemoverTest#customPattern_removed` | 保留行为。去除页码、版权等模板文字，保留正常内容和非文本元素 |
| 504 | `BoilerplateRemoverTest#nonTextElements_preserved` | 保留行为。去除页码、版权等模板文字，保留正常内容和非文本元素 |
| 505 | `CleanerPipelineTest#emptyPipeline_returnsOriginalDocument` | 保留行为。保留清洗器顺序、空流水线、元数据和非法输入检查 |
| 506 | `CleanerPipelineTest#singleCleaner_appliesOnce` | 保留行为。保留清洗器顺序、空流水线、元数据和非法输入检查 |
| 507 | `CleanerPipelineTest#multipleCleaners_appliedInOrder` | 保留行为。保留清洗器顺序、空流水线、元数据和非法输入检查 |
| 508 | `CleanerPipelineTest#metadata_preserved` | 保留行为。保留清洗器顺序、空流水线、元数据和非法输入检查 |
| 509 | `CleanerPipelineTest#nullDocument_throwsException` | 保留行为。保留清洗器顺序、空流水线、元数据和非法输入检查 |
| 510 | `CleanerPipelineTest#cleaners_returnsCleanerList` | 保留行为。保留清洗器顺序、空流水线、元数据和非法输入检查 |
| 511 | `ControlCharacterRemoverTest#zeroWidthCharacters_removed` | 保留行为。清理控制字符及空元素，保留合法换行和制表符 |
| 512 | `ControlCharacterRemoverTest#controlCharacters_removed` | 保留行为。清理控制字符及空元素，保留合法换行和制表符 |
| 513 | `ControlCharacterRemoverTest#newlinesAndTabs_preserved` | 保留行为。清理控制字符及空元素，保留合法换行和制表符 |
| 514 | `ControlCharacterRemoverTest#normalText_unchanged` | 保留行为。清理控制字符及空元素，保留合法换行和制表符 |
| 515 | `ControlCharacterRemoverTest#elementWithOnlyControlChars_removed` | 保留行为。清理控制字符及空元素，保留合法换行和制表符 |
| 516 | `ControlCharacterRemoverTest#headingContent_cleaned` | 保留行为。清理控制字符及空元素，保留合法换行和制表符 |
| 517 | `ControlCharacterRemoverTest#carriageReturn_preserved` | 保留行为。清理控制字符及空元素，保留合法换行和制表符 |
| 518 | `DuplicateRemoverTest#exactDuplicates_removed` | 保留行为。按文本、大小写与空白配置去重，保留非文本元素 |
| 519 | `DuplicateRemoverTest#caseInsensitiveDuplicates_removed` | 保留行为。按文本、大小写与空白配置去重，保留非文本元素 |
| 520 | `DuplicateRemoverTest#whitespaceDifference_treatedAsDuplicate` | 保留行为。按文本、大小写与空白配置去重，保留非文本元素 |
| 521 | `DuplicateRemoverTest#noDuplicates_allKept` | 保留行为。按文本、大小写与空白配置去重，保留非文本元素 |
| 522 | `DuplicateRemoverTest#duplicateHeading_removed` | 保留行为。按文本、大小写与空白配置去重，保留非文本元素 |
| 523 | `DuplicateRemoverTest#nonTextElements_preserved` | 保留行为。按文本、大小写与空白配置去重，保留非文本元素 |
| 524 | `ImageStrategyCleanerTest#keepStrategy_imagesPreserved` | 保留行为。根据策略保留或移除图片，验证默认值和空策略 |
| 525 | `ImageStrategyCleanerTest#keepStrategyDefault_imagesPreserved` | 保留行为。根据策略保留或移除图片，验证默认值和空策略 |
| 526 | `ImageStrategyCleanerTest#removeStrategy_imagesRemoved` | 保留行为。根据策略保留或移除图片，验证默认值和空策略 |
| 527 | `ImageStrategyCleanerTest#removeStrategy_noImages_unchanged` | 保留行为。根据策略保留或移除图片，验证默认值和空策略 |
| 528 | `ImageStrategyCleanerTest#nullStrategy_throwsException` | 保留行为。根据策略保留或移除图片，验证默认值和空策略 |
| 529 | `ShortFragmentMergerTest#shortFragmentMergedIntoPrevious` | 保留行为。阈值和段落结构控制短片段合并，不越过标题或非文本边界 |
| 530 | `ShortFragmentMergerTest#firstElementShort_notMerged` | 保留行为。阈值和段落结构控制短片段合并，不越过标题或非文本边界 |
| 531 | `ShortFragmentMergerTest#previousIsHeading_shortTextNotMerged` | 保留行为。阈值和段落结构控制短片段合并，不越过标题或非文本边界 |
| 532 | `ShortFragmentMergerTest#nonTextElements_unaffected` | 保留行为。阈值和段落结构控制短片段合并，不越过标题或非文本边界 |
| 533 | `ShortFragmentMergerTest#multipleShortFragments_mergedSequentially` | 保留行为。阈值和段落结构控制短片段合并，不越过标题或非文本边界 |
| 534 | `ShortFragmentMergerTest#customThreshold` | 保留行为。阈值和段落结构控制短片段合并，不越过标题或非文本边界 |
| 535 | `TableSerializerTest#tableWithHeaders_serializedToMarkdown` | 保留行为。表头、空表及 Markdown 输出保持语义、位置和元数据 |
| 536 | `TableSerializerTest#tableWithoutHeaders_firstRowAsHeader` | 保留行为。表头、空表及 Markdown 输出保持语义、位置和元数据 |
| 537 | `TableSerializerTest#emptyTable_removed` | 保留行为。表头、空表及 Markdown 输出保持语义、位置和元数据 |
| 538 | `TableSerializerTest#nonTableElements_unchanged` | 保留行为。表头、空表及 Markdown 输出保持语义、位置和元数据 |
| 539 | `TableSerializerTest#positionAndMetadata_preserved` | 保留行为。表头、空表及 Markdown 输出保持语义、位置和元数据 |
| 540 | `UnicodeNormalizerTest#fullwidthAscii_convertedToHalfwidth` | 保留行为。验证全角字符、NFC 和中英文标题正文的规范化 |
| 541 | `UnicodeNormalizerTest#fullwidthDigits_converted` | 保留行为。验证全角字符、NFC 和中英文标题正文的规范化 |
| 542 | `UnicodeNormalizerTest#fullwidthSymbols_converted` | 保留行为。验证全角字符、NFC 和中英文标题正文的规范化 |
| 543 | `UnicodeNormalizerTest#fullwidthSpace_convertedToHalfwidth` | 保留行为。验证全角字符、NFC 和中英文标题正文的规范化 |
| 544 | `UnicodeNormalizerTest#nfcNormalization_applied` | 保留行为。验证全角字符、NFC 和中英文标题正文的规范化 |
| 545 | `UnicodeNormalizerTest#normalAscii_unchanged` | 保留行为。验证全角字符、NFC 和中英文标题正文的规范化 |
| 546 | `UnicodeNormalizerTest#headingContent_normalized` | 保留行为。验证全角字符、NFC 和中英文标题正文的规范化 |
| 547 | `UnicodeNormalizerTest#chineseText_unchanged` | 保留行为。验证全角字符、NFC 和中英文标题正文的规范化 |
| 548 | `WhitespaceNormalizerTest#multipleSpaces_collapsed` | 保留行为。合并空白并清理空元素，保留标题、图片、位置与元数据 |
| 549 | `WhitespaceNormalizerTest#leadingTrailingWhitespace_trimmed` | 保留行为。合并空白并清理空元素，保留标题、图片、位置与元数据 |
| 550 | `WhitespaceNormalizerTest#tabsAndNewlines_normalized` | 保留行为。合并空白并清理空元素，保留标题、图片、位置与元数据 |
| 551 | `WhitespaceNormalizerTest#noWhitespace_unchanged` | 保留行为。合并空白并清理空元素，保留标题、图片、位置与元数据 |
| 552 | `WhitespaceNormalizerTest#blankAfterNormalization_removed` | 保留行为。合并空白并清理空元素，保留标题、图片、位置与元数据 |
| 553 | `WhitespaceNormalizerTest#headingContent_normalized` | 保留行为。合并空白并清理空元素，保留标题、图片、位置与元数据 |
| 554 | `WhitespaceNormalizerTest#imageElement_passedThrough` | 保留行为。合并空白并清理空元素，保留标题、图片、位置与元数据 |
| 555 | `WhitespaceNormalizerTest#positionAndMetadata_preserved` | 保留行为。合并空白并清理空元素，保留标题、图片、位置与元数据 |
| 556 | `HtmlDocumentReaderTest#readsNestedBlocksAndInlineTextInOrder` | 保留行为。保留嵌套块与行内内容顺序、换行和表格结构，忽略脚本及样式 |
| 557 | `HtmlDocumentReaderTest#preservesInlineWhitespaceAndBreaks` | 保留行为。保留嵌套块与行内内容顺序、换行和表格结构，忽略脚本及样式 |
| 558 | `HtmlDocumentReaderTest#preservesBlocksNestedInInlineContainers` | 保留行为。保留嵌套块与行内内容顺序、换行和表格结构，忽略脚本及样式 |
| 559 | `HtmlDocumentReaderTest#doesNotDuplicateNestedTableCells` | 保留行为。保留嵌套块与行内内容顺序、换行和表格结构，忽略脚本及样式 |
| 560 | `HtmlDocumentReaderTest#preservesStructuredElementsAndIgnoresScriptsAndStyles` | 保留行为。保留嵌套块与行内内容顺序、换行和表格结构，忽略脚本及样式 |
| 561 | `MarkdownDocumentReaderTest#readsNestedListsAndQuotesInOrderWithoutDuplicates` | 保留行为。保留列表、引用、标题、代码块和换行的原文顺序，避免重复 |
| 562 | `MarkdownDocumentReaderTest#preservesHeadingsAndCodeBlocksNestedInContainers` | 保留行为。保留列表、引用、标题、代码块和换行的原文顺序，避免重复 |
| 563 | `MarkdownDocumentReaderTest#preservesInlineWhitespaceAndLineBreaks` | 保留行为。保留列表、引用、标题、代码块和换行的原文顺序，避免重复 |
| 564 | `PdfDocumentReaderTest#normalPdf_notScanned` | 保留行为。按文字量和图片覆盖率识别扫描件，验证阈值、OCR 调用条件和无引擎行为 |
| 565 | `PdfDocumentReaderTest#emptyPdf_detectedAsScanned` | 保留行为。按文字量和图片覆盖率识别扫描件，验证阈值、OCR 调用条件和无引擎行为 |
| 566 | `PdfDocumentReaderTest#scannedPdf_withoutOcrEngine_returnsSparseText` | 保留行为。按文字量和图片覆盖率识别扫描件，验证阈值、OCR 调用条件和无引擎行为 |
| 567 | `PdfDocumentReaderTest#scannedPdf_withOcrEngine_usesOcr` | 保留行为。按文字量和图片覆盖率识别扫描件，验证阈值、OCR 调用条件和无引擎行为 |
| 568 | `PdfDocumentReaderTest#normalPdf_withOcrEngine_doesNotUseOcr` | 保留行为。按文字量和图片覆盖率识别扫描件，验证阈值、OCR 调用条件和无引擎行为 |
| 569 | `PdfDocumentReaderTest#customThreshold_controlsDetection` | 保留行为。按文字量和图片覆盖率识别扫描件，验证阈值、OCR 调用条件和无引擎行为 |
| 570 | `PdfDocumentReaderTest#scannedPdf_imageCovered_detectedByCoverage` | 保留行为。按文字量和图片覆盖率识别扫描件，验证阈值、OCR 调用条件和无引擎行为 |
| 571 | `PdfDocumentReaderTest#normalPdf_withSmallImage_notScanned` | 保留行为。按文字量和图片覆盖率识别扫描件，验证阈值、OCR 调用条件和无引擎行为 |
| 572 | `PdfDocumentReaderTest#highLargeImageThreshold_suppressesImageDetection` | 保留行为。按文字量和图片覆盖率识别扫描件，验证阈值、OCR 调用条件和无引擎行为 |
| 573 | `CompositeDocumentSplitterTest#split_mergesParentMetadataIntoSecondaryChunks` | 保留行为。二次切分继承来源和父片段元数据 |
| 574 | `HeaderDocumentSplitterTest#split_attachesHeadingMetadataToTextAndAtomicChunks` | 保留行为。标题信息传递到文本和不可分割元素 |
| 575 | `ModelDocumentSplitterTest#split_normalText_returnsLlmChunks` | 保留行为。应用组合解析与模型，验证原子元素、分段限制、提示模板、重试和回退 |
| 576 | `ModelDocumentSplitterTest#split_singleChunk_returnsOneChunk` | 保留行为。应用组合解析与模型，验证原子元素、分段限制、提示模板、重试和回退 |
| 577 | `ModelDocumentSplitterTest#split_atomicElements_passedThroughDirectly` | 保留行为。应用组合解析与模型，验证原子元素、分段限制、提示模板、重试和回退 |
| 578 | `ModelDocumentSplitterTest#split_malformedJson_retriesAndSucceeds` | 保留行为。应用组合解析与模型，验证原子元素、分段限制、提示模板、重试和回退 |
| 579 | `ModelDocumentSplitterTest#split_allRetriesFail_usesFallbackSplit` | 保留行为。应用组合解析与模型，验证原子元素、分段限制、提示模板、重试和回退 |
| 580 | `ModelDocumentSplitterTest#split_jsonWithExtraText_retriesAndFallsBack` | 主动变更。结构化响应夹带额外文本时按解析错误处理，验证有界重试和回退 |
| 581 | `ModelDocumentSplitterTest#split_longText_splitsIntoMultipleSegments` | 保留行为。应用组合解析与模型，验证原子元素、分段限制、提示模板、重试和回退 |
| 582 | `ModelDocumentSplitterTest#split_emptyDocument_returnsEmptyList` | 保留行为。应用组合解析与模型，验证原子元素、分段限制、提示模板、重试和回退 |
| 583 | `ModelDocumentSplitterTest#build_zeroTargetChunkSize_throwsException` | 保留行为。应用组合解析与模型，验证原子元素、分段限制、提示模板、重试和回退 |
| 584 | `ModelDocumentSplitterTest#build_segmentSizeSmallerThanTargetChunkSize_throwsException` | 保留行为。应用组合解析与模型，验证原子元素、分段限制、提示模板、重试和回退 |
| 585 | `ModelDocumentSplitterTest#build_nullLlm_throwsException` | 保留行为。应用组合解析与模型，验证原子元素、分段限制、提示模板、重试和回退 |
| 586 | `ModelDocumentSplitterTest#split_oversizedAtomicElement_marksOversized` | 保留行为。应用组合解析与模型，验证原子元素、分段限制、提示模板、重试和回退 |
| 587 | `ModelDocumentSplitterTest#split_customPromptTemplate_usedInLlmCall` | 保留行为。应用组合解析与模型，验证原子元素、分段限制、提示模板、重试和回退 |
| 588 | `RecursiveCharacterSplitterTest#split_keepsSeparatorWithoutDuplication` | 保留行为。保留分隔符、原子元素及元数据，限制重叠和超长片段 |
| 589 | `RecursiveCharacterSplitterTest#split_preservesAtomicElementsAndMetadata` | 保留行为。保留分隔符、原子元素及元数据，限制重叠和超长片段 |
| 590 | `RecursiveCharacterSplitterTest#build_overlapNotSmallerThanChunkSize_throwsException` | 保留行为。保留分隔符、原子元素及元数据，限制重叠和超长片段 |
| 591 | `RecursiveCharacterSplitterTest#split_oversizedAtomicElement_marksOversized` | 保留行为。保留分隔符、原子元素及元数据，限制重叠和超长片段 |
| 592 | `SemanticSplitterTest#split_breaksAtSemanticBoundary` | 保留行为。由应用接入向量模型，保留语义边界和非法长度检查 |
| 593 | `SemanticSplitterTest#build_negativeMaxChunkSize_throwsException` | 保留行为。由应用接入向量模型，保留语义边界和非法长度检查 |

## 实施与验收证据

- 先对缺失的类型和边界建立测试。七组专项按计划重跑，分别为 10、64、17、17、8、17、19 项，全部通过。`doc clean verify` 通过文档模块 120 项，`app clean test` 通过含依赖的 711 项。补测确认共享子树也受 32 层限制，分段保留前导空白，不合并具有独立位置的正文。
- 原件沿用 `22c377b` 的 7 份字节。普通 PDF 11 页未触发 OCR，扫描件 16 页按原页码各识别一次。对原图运行本地 Tesseract 5.3.4 与 RapidOCR 3.10.0，均命中预期标识。以 130 DPI 对扫描 PDF 运行 Tesseract，16 页均有识别文本。未把内容或识别结果写入日志。常规构建只使用受控替身和 Java 子进程。
- 缺少 OCR 时保留 PDF 原始稀疏文字和图片。图片解码及渲染使用单图 3200 万像素上限，宿主仍需控制总量。识别进程按单独参数传入路径，验证标准输出编码、长度、诊断隔离、退出码、超时、中断与临时图清理。
- 以 `partOffset` 表示处理后元素内的偏移，`charOffset` 保留来源起点。结构化模型片段只标明 `segmentOffset`。CSV 第 580 行维持原主动变更分类，其余 103 项保留行为。文档模块独立编译与静态依赖检查通过，格式库可选。

## 首轮评审回归

- 独立评审指出组合切分会把生成文字的偏移继承到原文字段。使用长度 4 的父片和长度 2 的模型输入复现，第三个来源段误记为 0。按两种切分顺序保留绝对来源段起点并移除生成文字的片内偏移。模型回退到原文时叠加两级偏移。
- 复现了窗口开头的空白被作为单独的切分结果而丢失。保留分隔符时忽略只能产生空白的断点。增加带空格、空行、前导空白和补充码点的拼接及定位断言。
- 用 POI 构造表内图片后接正文的 DOCX，原实现只得到表格和正文。现在按嵌入次序把图片紧随表格交付，复核图片字节与表格坐标。CSV 第 515、552 行补充仅含 U+200B 和 U+00A0 的元素及其前后正文。
- 先复现两个定位断言、空格拼接和表内图片四个断言偏差，修复后五个相关测试类共 43 项通过。
- 修复后七组专项依次通过 10、64、18、17、8、18、21 项，文档模块 clean verify 通过 122 项。独立程序再以重新打包后的 JAR 验证两种组合次序。

## 第二轮评审回归

- 一级标题 H 和正文 abcd 都无坐标时，合并后切出 ab、cd 曾错误指向长度只有 1 的首元素。合并片改记两端包含的元素范围。以标题、递归、模型多次切分验证全程省略单元素序号和元素内偏移，独立定位的正文仍保留精确位置。
- 将 Word 段落内嵌的内容控件与块级控件写出再读，复现段内输出对象标识、块级直接跳过。改读 POI 的控件内容并验证重复读取一致。
- 将标题切分与结构化模型、语义模型及嵌套组合串联，复现超长原子片漏标。各级提供无模型调用的预算判断，验证代码、表格、图片、标题及调用数。以上三处共四个断言先复现，修正后相关四个类 30 项通过。
- 最新七组专项依次通过 10、64、19、17、8、19、23 项，文档模块 clean verify 通过 124 项。

## 第三轮评审回归

- 仅调用控件的文字投影仍会漏掉内层段内控件与图片。将唯一的图片关系放入段内控件和块级控件下的嵌套控件，写出重读，修复前预期 7 个元素只得到 2 个。标题与表格放进块级控件后也丢失结构。
- 由 POI 加载主文档与关联资源，统一按正文 XML 顺序处理段落、标题、表格、控件、文字与图片引用，跳过属性与删除内容。初次处理兼容分支时只读第一个 Choice，没有时取 Fallback。覆盖嵌图字节、位置、重复读取与表内控件。另复现并处理顶层兼容分支被跳过的情况。DOCX 7 项全部通过。

## 兼容分支复验

独立复审通过后，按非阻断建议补测未知命名空间。最初固定选第一项会跳过可读正文。现按声明处及父级命名空间检查每个 Requires 前缀，选择第一项全部受支持的分支。支持正文和基本 DrawingML 图像、VML 引用，其他扩展用 Fallback。覆盖第二项可读、混合前缀、备用段落和单次输出。相同用例先复现，调整后 DOCX 7 项通过。
