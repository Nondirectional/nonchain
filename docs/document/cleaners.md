# 文档清洗管道

`CleanerPipeline.of(...)` 按声明顺序处理文档。先保留原始来源，在副本上清洗。从[最小示例](model.md#读取清洗和切分)中的 `WhitespaceNormalizer` 开始，按搜索需求逐项加入规则。每增加一步，都应选择有代表性的原件检查正文、结构与来源是否仍能对应。

| 问题 | 可选步骤 | 需要验证的边界 |
| --- | --- | --- |
| 字符形式不一致或包含控制字符 | `UnicodeNormalizer`、`ControlCharacterRemover` | 清洗后文字长度和位置可能变化 |
| 连续空白干扰搜索 | `WhitespaceNormalizer` | 元素内的连续空白会合并，保留格式的文本需要另行核对 |
| 页码或重复声明 | `BoilerplateRemover` | 为规则准备不应删除的业务反例 |
| 多处重复段落 | `DuplicateRemover` | 整篇文档的正文和标题都会参与去重，可能丢失第二处出处 |
| 太多短段落 | `ShortFragmentMerger` | 只合并同页且元数据一致的短正文 |
| 表格或图片无法直接进入文本索引 | `TableSerializer`、`ImageStrategyCleaner` | 先决定是否需要保留结构、原图或 OCR 文字 |

需要逐条回查原文时，允许两个位置拥有相同的正文。用来源、版本和片段序号区分它们。规则改变后按[版本化入库](../knowledge/store.md)生成新版本。
