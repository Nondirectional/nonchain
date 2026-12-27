# P6-04 实施前核对

| 依据 | 现状与处理 | 回归 |
| --- | --- | --- |
| `chain/src/main/java/com/non/chain/knowledge/SearchRequest.java:175–190,266–272` | size 同时影响默认召回与候选。显式拆分四个窗口 | CSV 301–305、309–314、343–344 |
| `chain-elasticsearch/src/main/java/com/non/chain/knowledge/elasticsearch/HybridRetriever.java:56–61,139–207`、`ElasticsearchKnowledgeStore.java:116–129` | 旧客户端融合时已按最终 size 截断，然后才执行重排。提前丢失有价值的段落 | CSV 217、306–308、315–319、345，另加 4 进 3、50 选 5 和按来源区分相同正文 |
| `nonchain-model/src/main/java/io/github/nondirectional/nonchain/model/RerankModel.java:5–20`、`providers/nonchain-openai/src/main/java/io/github/nondirectional/nonchain/openai/OpenAICompatibleReranker.java:40–59` | 适配器只持有文本，响应的下标属于原批次 | CSV 253–256、260、262。用本机回环 HTTP 校验请求元素和返回引用 |
| `chain/src/main/java/com/non/chain/knowledge/RetrievalDebugInfo.java:105–181`、`RetrievalResponse.java:36–57` | 可变构造器和隐含开关无法明确诊断授权 | CSV 263–282、287–294、320–323。分别验证快照、遥测与业务诊断 |
| `chain-elasticsearch/src/main/java/com/non/chain/knowledge/elasticsearch/ElasticsearchKnowledgeStore.java:146–178`、`nonchain-rag/src/main/java/io/github/nondirectional/nonchain/rag/IndexedDocument.java` | 按旧文档 ID 和位置无法排除其他版本，窗口求和还可能溢出 | CSV 202–216。固定范围和版本，长整型求上界，完整核对起止与前后标记 |

## 逐项迁移

按 CSV 行号对照原方法。目标方法由本地和隔离的 JDK 21 报告共同核对。

| 行 | 目标测试 | 行为 |
| --- | --- | --- |
| 202 | `ContextExpansionRequestTest#includesCenterByDefault` | 主动变更。默认只包含中心片段，完整引用必须绑定租户、知识库、文档和版本 |
| 203 | `ContextExpansionRequestTest#preservesScopeAndBothWindows` | 保留行为。相邻片段窗口、中心片段与知识库范围需合法，非法或空窗口被拒绝 |
| 204 | `ContextExpansionRequestTest#requiresDocumentAndScope` | 保留行为。相邻片段窗口、中心片段与知识库范围需合法，非法或空窗口被拒绝 |
| 205 | `ContextExpansionRequestTest#rejectsNegativeIndicesOrWindows` | 保留行为。相邻片段窗口、中心片段与知识库范围需合法，非法或空窗口被拒绝 |
| 206 | `ContextExpansionRequestTest#rejectsNegativeIndicesOrWindows` | 保留行为。相邻片段窗口、中心片段与知识库范围需合法，非法或空窗口被拒绝 |
| 207 | `ContextExpansionRequestTest#rejectsNegativeIndicesOrWindows` | 保留行为。相邻片段窗口、中心片段与知识库范围需合法，非法或空窗口被拒绝 |
| 208 | `ContextExpansionRequestTest#excludesCenterOnlyWithNonEmptyWindow` | 保留行为。相邻片段窗口、中心片段与知识库范围需合法，非法或空窗口被拒绝 |
| 209 | `ContextExpansionRequestTest#requiresDocumentAndScope` | 保留行为。相邻片段窗口、中心片段与知识库范围需合法，非法或空窗口被拒绝 |
| 210 | `ContextExpansionResultTest#keepsBoundsAndFlags` | 保留行为。扩展结果不可变，保留起止位置、边界标记与空结果 |
| 211 | `ContextExpansionResultTest#snapshotsChunks` | 保留行为。扩展结果不可变，保留起止位置、边界标记与空结果 |
| 212 | `ContextExpansionResultTest#emptyHasNoBounds` | 保留行为。扩展结果不可变，保留起止位置、边界标记与空结果 |
| 213 | `ContextExpansionResultTest#rejectsInvalidChunksOrRanges` | 主动变更。不可变片段集合拒绝 null 元素并抛出 NullPointerException |
| 214 | `ContextExpansionResultTest#rejectsInvalidChunksOrRanges` | 保留行为。扩展结果不可变，保留起止位置、边界标记与空结果 |
| 215 | `ContextExpansionResultTest#rejectsInvalidChunksOrRanges` | 保留行为。扩展结果不可变，保留起止位置、边界标记与空结果 |
| 216 | `ContextExpansionResultTest#rejectsInvalidChunksOrRanges` | 保留行为。扩展结果不可变，保留起止位置、边界标记与空结果 |
| 217 | `FusionStrategyTest#supportsBothStrategiesAndDefaultsToEqualWeightRrf` | 保留行为。保留倒数排名融合和线性融合能力 |
| 253 | `RerankerTest#rejectsNullQuery` | 保留行为。拒绝空查询，无候选时不调用评分服务 |
| 254 | `RerankerTest#rejectsBlankQuery` | 保留行为。拒绝空查询，无候选时不调用评分服务 |
| 255 | `RerankerTest#emptySkipsService` | 保留行为。拒绝空查询，无候选时不调用评分服务 |
| 256 | `RerankerTest#nullSkipsService` | 保留行为。拒绝空查询，无候选时不调用评分服务 |
| 260 | `RerankMappingTest#mapsServiceOrderAndScoresToExactChunks` | 主动变更。将评分响应的索引 2、0 映射回 c3、c1，保留分数、顺序、来源和元数据 |
| 262 | `RerankMappingTest#skipsInvalidIndicesWithoutInventingSources` | 主动变更。忽略无效响应索引，保留有效候选及原始片段标识 |
| 263 | `RetrievalDiagnosticsTest#minimalDiagnostics` | 主动变更。最小诊断固定记录各路上限、实际命中数量、融合位置与耗时，移除可空的分析器和性能剖析字段 |
| 264 | `RetrievalDiagnosticsTest#rejectsInvalidResultCount` | 保留行为。拒绝非正的请求条数，分别覆盖零和负数 |
| 265 | `RetrievalDiagnosticsTest#rejectsInvalidResultCount` | 保留行为。拒绝非正的请求条数，分别覆盖零和负数 |
| 266 | `RetrievalDiagnosticsTest#rejectsInvalidRecallWindows` | 保留行为。拒绝非正的召回窗口，分别覆盖零和负数 |
| 267 | `RetrievalDiagnosticsTest#rejectsInvalidRecallWindows` | 保留行为。拒绝非正的召回窗口，分别覆盖零和负数 |
| 268 | `RetrievalDiagnosticsTest#rejectsInvalidCandidateCount` | 保留行为。拒绝非正的候选数，分别覆盖零和负数 |
| 269 | `RetrievalDiagnosticsTest#rejectsInvalidCandidateCount` | 保留行为。拒绝非正的候选数，分别覆盖零和负数 |
| 270 | `RetrievalDiagnosticsTest#validatesElapsedTime` | 保留行为。耗时允许零，拒绝负数 |
| 271 | `RetrievalDiagnosticsTest#keepsWindowsCountsAndFusionLocation` | 主动变更。完整诊断分别记录召回窗口、融合候选、最终返回数和融合位置 |
| 272 | `RetrievalDiagnosticsTest#snapshotsFilterAndLaneNames` | 保留行为。保留耗时、召回参数、过滤与匹配来源的输入校验和不可变快照 |
| 273 | `RetrievalDiagnosticsTest#snapshotsFilterAndLaneNames` | 保留行为。保留耗时、召回参数、过滤与匹配来源的输入校验和不可变快照 |
| 274 | `RetrievalDiagnosticsTest#rejectsInvalidNames` | 主动变更。不可变过滤名称集合拒绝 null 元素并抛出 NullPointerException |
| 275 | `RetrievalDiagnosticsTest#rejectsInvalidNames` | 保留行为。保留耗时、召回参数、过滤与匹配来源的输入校验和不可变快照 |
| 276 | `RetrievalDiagnosticsTest#rejectsInvalidNames` | 主动变更。不可变召回路径集合拒绝 null 元素并抛出 NullPointerException |
| 277 | `RetrievalDiagnosticsTest#rejectsInvalidNames` | 保留行为。保留耗时、召回参数、过滤与匹配来源的输入校验和不可变快照 |
| 278 | `RetrievalDiagnosticsTest#independentSnapshotsReplaceNames` | 主动变更。以不可变诊断快照验证列表替换和空集合，无需依赖旧可变构造器 |
| 279 | `RetrievalDiagnosticsTest#independentSnapshotsReplaceNames` | 主动变更。以不可变诊断快照验证列表替换和空集合，无需依赖旧可变构造器 |
| 280 | `RetrievalDiagnosticsTest#emptyNamesDoNotInheritHistory` | 主动变更。以不可变诊断快照验证列表替换和空集合，无需依赖旧可变构造器 |
| 281 | `RetrievalDiagnosticsTest#emptyNamesDoNotInheritHistory` | 主动变更。以不可变诊断快照验证列表替换和空集合，无需依赖旧可变构造器 |
| 282 | `RetrievalDiagnosticsTest#validatesElapsedTime` | 保留行为。耗时允许零，拒绝负数 |
| 287 | `RetrievalResponseTest#compactByDefault` | 保留行为。正常或空结果都保持结果顺序和不可变性，诊断可选 |
| 288 | `RetrievalResponseTest#diagnosticsAreTopLevel` | 主动变更。顶层可选诊断只提供固定统计与路径名称，省去后端分析器和原始调试配置 |
| 289 | `RetrievalResponseTest#preservesOrder` | 保留行为。正常或空结果都保持结果顺序和不可变性，诊断可选 |
| 290 | `RetrievalResponseTest#snapshotsResults` | 保留行为。正常或空结果都保持结果顺序和不可变性，诊断可选 |
| 291 | `RetrievalResponseTest#updatedSnapshotDoesNotChangePriorResults` | 主动变更。新响应按不可变集合验证更新和空元素处理 |
| 292 | `RetrievalResponseTest#nullElementsAreRejected` | 主动变更。新响应按不可变集合验证更新和空元素处理 |
| 293 | `RetrievalResponseTest#emptyIsRepresentable` | 保留行为。正常或空结果都保持结果顺序和不可变性，诊断可选 |
| 294 | `RetrievalResponseTest#emptyDoesNotReuseEarlierResults` | 主动变更。新响应按不可变集合验证更新和空元素处理 |
| 301 | `RetrievalWindowsTest#explicitDefaults` | 主动变更。显式区分各路召回、融合候选和最终条数，不保留旧的默认倍数公式 |
| 302 | `RetrievalWindowsTest#explicitDefaults` | 主动变更。显式区分各路召回、融合候选和最终条数，不保留旧的默认倍数公式 |
| 303 | `RetrievalWindowsTest#windowsDoNotScaleWithTopK` | 主动变更。显式区分各路召回、融合候选和最终条数，不保留旧的默认倍数公式 |
| 304 | `RetrievalWindowsTest#explicitDefaults` | 主动变更。显式区分各路召回、融合候选和最终条数，不保留旧的默认倍数公式 |
| 305 | `RetrievalWindowsTest#windowsDoNotScaleWithTopK` | 主动变更。显式区分各路召回、融合候选和最终条数，不保留旧的默认倍数公式 |
| 306 | `FusionStrategyTest#supportsBothStrategiesAndDefaultsToEqualWeightRrf` | 保留行为。保留融合方式与参数校验，验证权重和排名效果 |
| 307 | `FusionStrategyTest#supportsBothStrategiesAndDefaultsToEqualWeightRrf` | 保留行为。保留融合方式与参数校验，验证权重和排名效果 |
| 308 | `FusionStrategyTest#supportsBothStrategiesAndDefaultsToEqualWeightRrf` | 保留行为。保留融合方式与参数校验，验证权重和排名效果 |
| 309 | `RetrievalWindowsTest#validatesTopK` | 主动变更。逐层验证正数与边界，候选数约束和重排后的截断单独断言 |
| 310 | `RetrievalWindowsTest#validatesTopK` | 主动变更。逐层验证正数与边界，候选数约束和重排后的截断单独断言 |
| 311 | `RetrievalWindowsTest#eachLaneMustCoverCandidateCount` | 主动变更。逐层验证正数与边界，候选数约束和重排后的截断单独断言 |
| 312 | `RetrievalWindowsTest#equalBoundsAreAllowed` | 主动变更。逐层验证正数与边界，候选数约束和重排后的截断单独断言 |
| 313 | `RetrievalWindowsTest#validatesCandidateLimit` | 主动变更。逐层验证正数与边界，候选数约束和重排后的截断单独断言 |
| 314 | `RetrievalWindowsTest#validatesCandidateLimit` | 主动变更。逐层验证正数与边界，候选数约束和重排后的截断单独断言 |
| 315 | `FusionStrategyTest#rejectsMissingStrategyOrInvalidWeights` | 保留行为。保留融合方式与参数校验，验证权重和排名效果 |
| 316 | `FusionStrategyTest#rejectsMissingStrategyOrInvalidWeights` | 保留行为。保留融合方式与参数校验，验证权重和排名效果 |
| 317 | `FusionStrategyTest#rejectsMissingStrategyOrInvalidWeights` | 保留行为。保留融合方式与参数校验，验证权重和排名效果 |
| 318 | `FusionStrategyTest#rejectsMissingStrategyOrInvalidWeights` | 保留行为。保留融合方式与参数校验，验证权重和排名效果 |
| 319 | `FusionStrategyTest#rejectsMissingStrategyOrInvalidWeights` | 主动变更。融合策略为必填参数，传入 null 时抛出 NullPointerException |
| 320 | `RetrievalDiagnosticsTest#noDiagnosticsByDefault` | 主动变更。验证诊断和遥测各自权限，Trace 开关不自动开放敏感检索内容 |
| 321 | `RetrievalDiagnosticsTest#telemetryDoesNotEnableDiagnostics` | 主动变更。验证诊断和遥测各自权限，Trace 开关不自动开放敏感检索内容 |
| 322 | `RetrievalDiagnosticsTest#diagnosticsDoNotRequireTelemetry` | 主动变更。验证诊断和遥测各自权限，Trace 开关不自动开放敏感检索内容 |
| 323 | `RetrievalDiagnosticsTest#bothChannelsReceiveOnlyMetadata` | 主动变更。验证诊断和遥测各自权限，Trace 开关不自动开放敏感检索内容 |
| 343 | `RetrievalWindowsTest#customizedLanesAndCandidateLimit` | 主动变更。逐层验证正数与边界，候选数约束和重排后的截断单独断言 |
| 344 | `RetrievalWindowsTest#customizedLanesAndCandidateLimit` | 主动变更。逐层验证正数与边界，候选数约束和重排后的截断单独断言 |
| 345 | `FusionStrategyTest#linearWeightsAffectOrder` | 保留行为。保留融合方式与参数校验，验证权重和排名效果 |

## 实施与验收证据

- 先按分片写测试再完成实现。窗口扩展 10 项、窗口融合和重排首轮 18 项、诊断及响应 23 项、完整检索首轮 9 项、回环 HTTP 映射 2 项通过。另补跨范围、评分响应、BM25 与写入专用存储等 4 项边界。`rag clean verify` 模块 85 项通过，`app clean test` 含依赖 811 项通过。
- 通过 `RetrieverTest` 核对 4 进 3 和 50 选 5，验证模型收到的是融合候选数。`RerankMappingTest` 用回环端点实际接收问题和文本，原始片段字段只在应用本地映射。迁移清单分配的 76 项均有目标方法，来源键和目标文件保持一致，分类按复核结果更新。
- 客户端实现两种融合。内存库按已绑定视图中的同一快照计算余弦与 BM25，供离线示例和后端契约测试使用。默认诊断关闭，遥测独立配置。

## 评审后复验

- 复现了超量召回的窗外矛盾和观测回调中断的情形。新补 `RetrieverTest` 在修正前有三项未通过。改为先对两路完整快照检查来源和唯一性，校验后再截窗。观测处单独隔离非致命错误。评分与成功遥测在冲突时均为零次。对照组的虚拟机错误、线程终止均继续传播。
- 补了 HTTP 相同正文的三个位置、前后非对称边界、中心默认窗口、枚举次序和紧凑响应。重新核对 CSV，将第 202、213、263、274、276、288、319 行改为主动变更并更新说明和本表。原 628 个方法来源与目标文件均保持一致。
- `RetrieverTest` 15 项、`rag clean verify` 模块 88 项、回环 `RerankMappingTest` 3 项、`app clean test` 含依赖 815 项全部通过。
