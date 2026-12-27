# 根据引用需求选择切分策略

先确定回答需要把用户带回哪里。只需要段落序号时，用 `TextSplitter.paragraphs().split(document.cleanText())`。需要定位文件、页码、章节或原元素时，把 `ParsedDocument` 交给文档切分器，保留每个 `TextChunk` 的元数据。

## 选择策略

| 输入和目标 | 建议用法 | 核对项 |
| --- | --- | --- |
| 一般正文，有明确大小限制 | `RecursiveCharacterSplitter.builder().chunkSize(512).chunkOverlap(48).build()` | 分隔符优先级、重叠和长文本末尾 |
| 带多层标题的手册 | `HeaderDocumentSplitter` | 选择标题级别，保存 `headingPath` |
| 先按章节再控制片段长度 | `CompositeDocumentSplitter` | 记录 `parentChunkIndex` 和原始元素范围 |
| 需要按模型语义分段 | 应用侧组合[语义切分器](../../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/SemanticSplitter.java) | 模型调用权限、并发、失败与费用 |

默认度量使用 Unicode 码点。`chunkOverlap` 占用同一片段预算。自定义 `ContentMeasure` 时保持结果确定、非负。表格、代码和图片默认保留整体，大于预算时可能带有 `oversized` 标记。宿主需要决定是否转文本、单独处理或跳过，避免把超长片段直接送给模型。

## 进入索引之前

[文档来源示例](model.md)保留行号。若先跳过无文本的图片，再按顺序入库，保存的 `chunkIndex` 可能与原序号不同。需要复原时用单独的标量字段记录原位置。模型改写过的文本只可标注对应来源范围，不能宣称是原文逐字引用。

[结构化切分示例](../../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/ModelDocumentSplitter.java)只接受完整输出。解析或字段错误最多重试两次，再按原文切分。取消和服务故障直接上报。接下来可按[版本化入库](../knowledge/store.md)保存片段。
