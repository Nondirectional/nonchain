# P6-05 实施前核对

| 证据 | 问题与决策 | 验证 |
| --- | --- | --- |
| `chain/src/main/java/com/non/chain/knowledge/SearchRequest.java:125–136,199–225,257–287`、`MetadataFilter.java:8–94` | 调用方的列表和过滤树是可变输入。绑定范围独立于附加条件，查询内只保留快照 | CSV 220–246、283、295–300、324–338、340–342、346–350 中的本阶段行 |
| `chain-elasticsearch/src/main/java/com/non/chain/knowledge/elasticsearch/ElasticsearchSearchSupport.java:40–79,181–239` | 旧实现按用户键拼接元数据路径，侧重按知识库过滤。改为固定键值字段、显式租户与知识库条件 | 同一物理索引放置多范围同名数据，核对嵌套条件、空结果和排名前过滤 |
| `chain-elasticsearch/src/main/java/com/non/chain/knowledge/elasticsearch/ElasticsearchKnowledgeStore.java:76–106`、`HybridRetriever.java:50–111` | 随机键和分批写入难以满足整版可见。P6-04 已在客户端实现融合 | 条件创建单条版本，竞争、丢失回执与两路真实返回测试 |
| `nonchain-rag/src/main/java/io/github/nondirectional/nonchain/rag/KnowledgeStore.java:5–35`、`Retriever.java`、`integrations/nonchain-elasticsearch/pom.xml` | 适配器尚无实现。只通过 rag 的完整引用、标量和数组接口消费模型结果 | BOM、jdeps、严格编译、两份独立验证报告 |
| 本机 Elasticsearch 9.5.5 临时节点 | 预实验验证 nested 片段嵌套字段、两种评分及外层范围过滤。按分数与片段序号排序后，内层命中 `_score` 为空，`sort[0]` 保留真实分数。显式保留原始向量可无损回读 | 回环 HTTP 响应和真实节点均验证排序、字段、来源与数值 |

## 逐项迁移

按 CSV 行号对照原方法。目标方法由本地和隔离的 JDK 21 报告共同核对。

| 行 | 目标测试 | 行为 |
| --- | --- | --- |
| 220 | `MetadataFilterTest#equalityMatchesExactFields` | 保留行为。保留比较、集合、存在性及复合逻辑，空值校验和表达式不可变 |
| 221 | `MetadataFilterTest#nonEqualityIncludesMissing` | 保留行为。保留比较、集合、存在性及复合逻辑，空值校验和表达式不可变 |
| 222 | `MetadataFilterTest#numericAndStringRanges` | 保留行为。保留比较、集合、存在性及复合逻辑，空值校验和表达式不可变 |
| 223 | `MetadataFilterTest#numericAndStringRanges` | 保留行为。保留比较、集合、存在性及复合逻辑，空值校验和表达式不可变 |
| 224 | `MetadataFilterTest#numericAndStringRanges` | 保留行为。保留比较、集合、存在性及复合逻辑，空值校验和表达式不可变 |
| 225 | `MetadataFilterTest#numericAndStringRanges` | 保留行为。保留比较、集合、存在性及复合逻辑，空值校验和表达式不可变 |
| 226 | `MetadataFilterTest#inCopiesAllCandidates` | 保留行为。保留比较、集合、存在性及复合逻辑，空值校验和表达式不可变 |
| 227 | `MetadataFilterTest#existenceRequiresOnlyAField` | 保留行为。保留比较、集合、存在性及复合逻辑，空值校验和表达式不可变 |
| 228 | `MetadataFilterTest#invalidConditionsFailFast` | 保留行为。保留比较、集合、存在性及复合逻辑，空值校验和表达式不可变 |
| 229 | `MetadataFilterTest#invalidConditionsFailFast` | 保留行为。保留比较、集合、存在性及复合逻辑，空值校验和表达式不可变 |
| 230 | `MetadataFilterTest#invalidConditionsFailFast` | 保留行为。保留比较、集合、存在性及复合逻辑，空值校验和表达式不可变 |
| 231 | `MetadataFilterTest#invalidConditionsFailFast` | 保留行为。保留比较、集合、存在性及复合逻辑，空值校验和表达式不可变 |
| 232 | `MetadataFilterTest#andRequiresAllChildren` | 保留行为。保留比较、集合、存在性及复合逻辑，空值校验和表达式不可变 |
| 233 | `MetadataFilterTest#invalidConjunctions` | 保留行为。保留比较、集合、存在性及复合逻辑，空值校验和表达式不可变 |
| 234 | `MetadataFilterTest#invalidConjunctions` | 保留行为。保留比较、集合、存在性及复合逻辑，空值校验和表达式不可变 |
| 235 | `MetadataFilterTest#invalidConjunctions` | 保留行为。保留比较、集合、存在性及复合逻辑，空值校验和表达式不可变 |
| 236 | `MetadataFilterTest#orRequiresAnyChild` | 保留行为。保留比较、集合、存在性及复合逻辑，空值校验和表达式不可变 |
| 237 | `MetadataFilterTest#invalidDisjunctions` | 保留行为。保留比较、集合、存在性及复合逻辑，空值校验和表达式不可变 |
| 238 | `MetadataFilterTest#invalidDisjunctions` | 保留行为。保留比较、集合、存在性及复合逻辑，空值校验和表达式不可变 |
| 239 | `MetadataFilterTest#negationUsesOneChild` | 保留行为。保留比较、集合、存在性及复合逻辑，空值校验和表达式不可变 |
| 240 | `MetadataFilterTest#negationUsesOneChild` | 保留行为。保留比较、集合、存在性及复合逻辑，空值校验和表达式不可变 |
| 241 | `MetadataFilterTest#immutableChildren` | 保留行为。保留比较、集合、存在性及复合逻辑，空值校验和表达式不可变 |
| 242 | `MetadataFilterTest#immutableChildren` | 保留行为。保留比较、集合、存在性及复合逻辑，空值校验和表达式不可变 |
| 243 | `MetadataFilterTest#immutableChildren` | 保留行为。保留比较、集合、存在性及复合逻辑，空值校验和表达式不可变 |
| 244 | `MetadataFilterTest#nestedExpressions` | 保留行为。保留比较、集合、存在性及复合逻辑，空值校验和表达式不可变 |
| 245 | `MetadataFilterTest#operationAndNodeTypes` | 主动变更。按过滤语义覆盖操作与节点类型，允许新增枚举成员 |
| 246 | `MetadataFilterTest#operationAndNodeTypes` | 主动变更。按过滤语义覆盖操作与节点类型，允许新增枚举成员 |
| 283 | `RetrievalModeTest#modeOrder` | 保留行为。区分关键词、向量和混合检索 |
| 295 | `QuerySelectionTest#selectsModeByAvailableInput` | 保留行为。根据文本和向量选择检索模式，拒绝无法形成查询的空输入 |
| 296 | `QuerySelectionTest#selectsModeByAvailableInput` | 保留行为。根据文本和向量选择检索模式，拒绝无法形成查询的空输入 |
| 297 | `QuerySelectionTest#selectsModeByAvailableInput` | 保留行为。根据文本和向量选择检索模式，拒绝无法形成查询的空输入 |
| 298 | `QuerySelectionTest#requiresAUsableQuery` | 保留行为。根据文本和向量选择检索模式，拒绝无法形成查询的空输入 |
| 299 | `QuerySelectionTest#requiresAUsableQuery` | 保留行为。根据文本和向量选择检索模式，拒绝无法形成查询的空输入 |
| 300 | `QuerySelectionTest#requiresAUsableQuery` | 保留行为。根据文本和向量选择检索模式，拒绝无法形成查询的空输入 |
| 324 | `QueryIsolationTest#copiesVectorInBothDirections` | 保留行为。防御性复制向量及范围集合，拒绝空标识，替换条件不得扩大授权范围 |
| 325 | `QueryIsolationTest#copiesVectorInBothDirections` | 保留行为。防御性复制向量及范围集合，拒绝空标识，替换条件不得扩大授权范围 |
| 326 | `QueryIsolationTest#immutableLists` | 保留行为。防御性复制向量及范围集合，拒绝空标识，替换条件不得扩大授权范围 |
| 327 | `QueryIsolationTest#immutableLists` | 保留行为。防御性复制向量及范围集合，拒绝空标识，替换条件不得扩大授权范围 |
| 328 | `QueryIsolationTest#immutableLists` | 保留行为。防御性复制向量及范围集合，拒绝空标识，替换条件不得扩大授权范围 |
| 329 | `QueryIsolationTest#rejectsMissingOrBlankIds` | 保留行为。防御性复制向量及范围集合，拒绝空标识，替换条件不得扩大授权范围 |
| 330 | `QueryIsolationTest#rejectsMissingOrBlankIds` | 保留行为。防御性复制向量及范围集合，拒绝空标识，替换条件不得扩大授权范围 |
| 331 | `QueryIsolationTest#rejectsMissingOrBlankIds` | 保留行为。防御性复制向量及范围集合，拒绝空标识，替换条件不得扩大授权范围 |
| 332 | `QueryIsolationTest#rejectsMissingOrBlankIds` | 保留行为。防御性复制向量及范围集合，拒绝空标识，替换条件不得扩大授权范围 |
| 333 | `QueryIsolationTest#rejectsMissingOrBlankIds` | 保留行为。防御性复制向量及范围集合，拒绝空标识，替换条件不得扩大授权范围 |
| 334 | `QueryIsolationTest#rejectsMissingOrBlankIds` | 保留行为。防御性复制向量及范围集合，拒绝空标识，替换条件不得扩大授权范围 |
| 335 | `QueryIsolationTest#replacesIdsAtTheBuilderBoundary` | 保留行为。防御性复制向量及范围集合，拒绝空标识，替换条件不得扩大授权范围 |
| 336 | `QueryIsolationTest#replacesIdsAtTheBuilderBoundary` | 保留行为。防御性复制向量及范围集合，拒绝空标识，替换条件不得扩大授权范围 |
| 337 | `QueryIsolationTest#replacesIdsAtTheBuilderBoundary` | 保留行为。防御性复制向量及范围集合，拒绝空标识，替换条件不得扩大授权范围 |
| 338 | `QueryIsolationTest#clearsAdditionalLimitsOnly` | 保留行为。防御性复制向量及范围集合，拒绝空标识，替换条件不得扩大授权范围 |
| 340 | `QuerySelectionTest#tracksSuppliedInputs` | 保留行为。保留查询规范化、文本向量存在性及过滤条件 |
| 341 | `QuerySelectionTest#tracksSuppliedInputs` | 保留行为。保留查询规范化、文本向量存在性及过滤条件 |
| 342 | `QuerySelectionTest#tracksSuppliedInputs` | 保留行为。保留查询规范化、文本向量存在性及过滤条件 |
| 346 | `QuerySelectionTest#trimsTextWithoutRewritingKeys` | 保留行为。保留查询规范化、文本向量存在性及过滤条件 |
| 347 | `QuerySelectionTest#preservesMetadataFilter` | 保留行为。保留查询规范化、文本向量存在性及过滤条件 |
| 348 | `QuerySelectionTest#preservesMetadataFilter` | 保留行为。保留查询规范化、文本向量存在性及过滤条件 |
| 349 | `QuerySelectionTest#canSetOrClearVectorOnOneBuilder` | 主动变更。统一构造查询，允许有文本时缺少向量 |
| 350 | `QuerySelectionTest#canSetOrClearVectorOnOneBuilder` | 主动变更。统一构造查询，允许有文本时缺少向量 |

## 实施与验收证据

首轮验证中，`MetadataFilterTest` 的 15 项与查询、范围和检索的 31 项聚焦验证通过，RAG 模块 120 项通过。`ElasticsearchStorageTest`、`ElasticsearchRecallTest` 和 `NumericKeyTest` 共 16 项离线验证通过。数字排序随机检查覆盖整型和浮点边界。两个模块及上游 `clean verify` 通过。

真实 9.5.5 节点发现极小向量直接求模下溢、极大向量写入失败。保留未索引的原始数组，在双精度下求模，将单位向量写入评分字段并对读回结果复核。`Float.MIN_VALUE` 与 `Float.MAX_VALUE` 实际读回和检索验证通过。`bash integrations/nonchain-elasticsearch/test-elasticsearch.sh -o` 在单独的回环节点通过 6 项测试，覆盖六路并发首次写入、同键重试、相邻段、跨版本全局窗口、同索引多范围隔离、两路排名前限制、评分调用次数和字段真值表。

补充 P6-04 的窗外冲突回归。在向量窗口为 2、两个父版本返回 3 段时，第三段与关键词路同一引用的原文冲突。先截断单路会漏检。`ElasticsearchRecallTest#validatesAgreementAcrossLanesBeforeTakingGlobalChunkWindows` 先复现漏检，再用 `new Recall(vectors, keywords).limit(windows)` 统一校验。按原版本缓存用于同分排序的 ID，避免比较器反复派生。

首轮独立评审的三处边界均已复现并修复。JDK 21 收到首字节后暂停正文，600 毫秒超时在 4 秒时仍未返回。改为对异步完整响应限时等待，超时或中断取消请求，区分超时、传输、HTTP 状态和结构错误。回归检查阻塞期间能关闭客户端、中断标记、评分与成功遥测零调用。内存库在已知维度时先校验向量长度再应用文档过滤，保留无权范围的直接空返回。真实 9.5.5 在 1536 MiB 堆上接受了 2100 万字符的单段，超过 Jackson 的默认读取限制。显式对齐写入与解码上限为 2000 万 UTF-16 代码单元，检查上限和超限 1。

复审前 RAG 已通过 121 项、ES 离线 19 项，三种超时和中断检查各 10 轮通过。边界复核在 2000 万个 UTF-16 代码单元上对 ASCII、中文和补充字符完成 JSON 序列化和解码。146 组字段条件与 3 个版本的 69 段在真实节点上逐项比对，顺序、内容和来源都与本地计算一致。复审后又补充 HTTP 408、504 和连接断开的分类断言，`ElasticsearchStorageTest` 的 10 项通过，ES 离线测试增至 20 项。
