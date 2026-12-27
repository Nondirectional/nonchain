# 从 Nonchain 0.x 升级到 1.0

1.0 需要 Java 21，移除了旧入口和旧的聚合库。现有应用与自定义适配器都要重新编译。先在独立环境完成构建和数据试迁移，再切换生产读写。下面的示例只使用合成数据，没有读取或转换现有数据库。

## 替换依赖

1. 保留可回退的 0.x 应用、配置和依赖清单。用 `java -version` 和 `mvn -version` 核对运行时及构建 JDK，统一编译目标、IDE、CI 和部署镜像。
2. 按[安装说明](../overview/installation.md)安装父 POM、BOM 和库，导入 `io.github.nondirectional:nonchain-bom`。移除 0.x 坐标。Java 包前缀改为 `io.github.nondirectional.nonchain`，类的职责也有变化。
3. 按下表选择模块，核对 `mvn dependency:tree -Dscope=runtime`，确认应用直接调用的 SDK、解析器和数据库驱动都有明确来源。用 `mvn clean verify` 重编译应用及扩展。

| 原模块 | 1.0 中的选择 |
| --- | --- |
| `chain` | 选用 `nonchain-model`、`nonchain-agent`、`nonchain-workflow` 或 `nonchain-rag`。兼容端点加 `nonchain-openai`，本机 Token 估算可选 `nonchain-jtokkit` |
| `chain-document` | `nonchain-document` 和所选格式的[解析依赖](../document/readers.md) |
| `chain-mysql`、`chain-postgres` | `nonchain-jdbc`，宿主提供数据源与对应驱动 |
| `chain-elasticsearch` | `nonchain-elasticsearch`，配合新的范围和版本化索引 |
| `chain-example` | 从[示例目录](../../examples/quickstarts/README.md)选择应用源码和最小依赖 |

## 改写代码

| 查找旧调用 | 替换入口和必须处理的变化 |
| --- | --- |
| `LLM.chat`、`streamChat`、`ChatResult`、`ChatChunk` | 使用 `ChatModel`、`ModelRequest`、`ModelResponse` 和 `ModelDelta`。先核对停止原因，再处理正文。未知用量保持为空 |
| `OpenAICompatibleLLM`、`DashscopeLLM`、`VLLM` | 改用 [OpenAICompatibleModel](../llm/openai-compatible-llm.md) 和对应协议模式，明确能力和客户端所有权 |
| `Agent.runWithContext`、`AgentRunContext`、`Agent.steer` | 共享 `AgentSpec` 和 `AgentRuntime`，每次创建 `RunRequest`。`run` 同步执行，`start` 返回 `RunHandle`。两种入口都由正文或思考监听器决定是否流式传输 |
| `ToolRegistry.execute`、旧工具回调 | 改用 `ToolCatalog`、`Tool.define` 或 `@ToolDef`。宿主提供身份和资源并[授权](../tool/run-context-authorization.md)。区分拒绝、失败、取消与成功 |
| `Message.note`、`AgentEvent.Complete` | 界面通知走 `onNotice`，进度走 `onEvent`，正文单独授权。按 `RunResult.status()` 判断终态，收到文字不代表写入完成 |
| `ChatMemoryStore` 和旧表 | 用 `SessionStore.load` 与带期望版本的 `append`。按完整会话键核对历史。外部操作另查回执 |
| `Graph`、`State` | 用 [Workflow<S>](../graph/workflow.md) 建模，按业务类型实现快照，保留失败节点和运行 ID |
| 旧文档切分、`SearchRequest` 和检索入口 | 从原件取得有序片段。用 `KnowledgeIndex` 写入，`SearchQuery` 查询，`RagPipeline` 返回引用或无命中 |

更多替换项与部署影响见[升级清单](../overview/module-boundaries-1.0.md#从-0x-升级)。先跑一个最小调用，再恢复会话、工具和持久化。工具改写期间先使用无外部副作用的替身。

## 验证旧消息导入

旧的 `MessageSerializer` 遇到没有 `llmVisible` 的记录会默认可见。1.0 的 `TranscriptCodec` 要求版本和有效结构，拒绝直接读取无版本旧记录。给旧 JSON 补一个版本号无法证明它可以发送给模型。

[测试专用导入示例](../../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/LegacyDataMigration.java)只支持一小部分旧文本消息和完整工具组。它需要两个互相独立的输入。

- `Export` 包含唯一的来源批次标识与按原顺序保存的 JSON 字符串。
- `Review` 来自宿主受控的核验记录。宿主在导入前通过旧系统的审计、归属和内容依据确认来源批次、目标 `SessionKey`、每条原始字符串和可见性。不得从待导入的 JSON 自行生成这份许可。示例不提供身份认证、审批系统或真实数据库搬运功能。

| 记录情况 | 导入判定 |
| --- | --- |
| 有布尔值 `llmVisible: true` 且独立核验为 `DECLARED_VISIBLE` | 可以继续校验结构 |
| 缺少该字段，宿主已单独证实该条确为模型交互，标注 `CONFIRMED_MISSING` | 只允许与核验字符串完全相同的那条记录继续 |
| 不可见、未核实、标记非布尔值、带 `kind`、旧多模态部分、版本字段、未知字段或系统角色 | 拒绝整批。界面记录按独立归档策略处理，图片另行核实后再转换 |
| 来源、目标归属、数量、内容或顺序不符，JSON 损坏，工具组缺少或错配回执 | 整批隔离，先查原件。不要自动补结果或执行历史工具 |

演示在转换前检查正文、调用和回执 ID、工具名和参数的原始类型。例如，数字 `1e400` 经 JSON 库重新编码后可能变成字符串 `"Infinity"`，必须在重编码前拒绝。逐条通过后再用 `Transcript` 核对整个消息序列。工具参数原样保存为不可信字符串，不能把历史参数当成新调用。验证完成后仅向从未使用的目标会话执行一次 `append(key, 0, entries)`。原会话清空后版本仍会递增，不能把空列表当作新目标。版本冲突应停止。提交响应丢失或回执异常时先回读核对，避免重放。

在仓库根目录执行以下命令。对应[旧方法第 383 行](../overview/test-migration-1.0.csv)的测试沿用旧输入和方法名，断言按 1.0 的可见性规则改写。

```sh
mvn -pl :integration-tests -am -Dtest=LegacyDataMigrationTest -Dsurefire.failIfNoSpecifiedTests=false clean test
```

[迁移测试](../../examples/integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/LegacyDataMigrationTest.java)还会模拟 8 个同时导入的请求和写入成功后丢失回执的情况。版本号只解决会话并发，批次是否已在其他目标导入还需宿主登记。

## 盘点历史数据

| 数据 | 试迁移前 | 验证方式 |
| --- | --- | --- |
| 会话 | 按租户、用户、Agent、会话建立独立映射。仅有 `conversationId` 时需额外的归属证据。给新结构使用独立数据库或独立表空间 | 比对每个会话的顺序、可见性、工具 ID、完整回执与新版本，重开存储再次检查 |
| 长期偏好与工作空间 | 独立核实同意、来源、版本和删除状态。作用域为租户、用户、Agent。不要从摘要自动生成偏好 | 同一用户开新会话能召回获准偏好，换用户、Agent 或租户均不可读取或改写 |
| Trace 与操作回执 | 按旧保留策略封存原始记录。运行 ID 不能单独证明归属。带正文的历史需要独立访问控制 | 新 Trace 默认关闭。启用元数据记录后核对结构，单独审批任何内容录制。按会话和运行 ID 查找，逐一对账结果不明的外部操作 |
| 向量索引 | 从可信原文、版本、片段位置、向量模型和维度建立新索引 | 核对重复导入、过滤前置、跨范围拒绝、引用和空结果。见[旧索引迁移](elasticsearch-only.md) |

## 切换和回退

1. 记录数据截止点并备份。先在隔离环境恢复一份旧版副本，确认读得回去。未获准或归属不清的内容先隔离，不向模型发送。
2. 选择少量已核验的会话和文档试迁移。按来源逐一核对成功、隔离和未处理数，检查没有遗漏、重复或跨归属合并。重跑[多用户验收](../../examples/integration-tests/README.md)和业务样本。
3. 暂停旧写入或使用宿主已有的增量对账机制，核对截止点之后的变化。确认新旧端数据一致、访问策略正常和读写可回查，再逐步切换流量。
4. 出现越界、记录缺失、版本不明或回执无法解释时立即停止新写入与切换。保留新端独有的数据及操作回执，按已验证的恢复方案切回旧应用和旧存储，逐条对账后再恢复写入。绝不自动重放发信、扣费等操作。

要复核 0.x 原始用法，可运行 `git show v0.11.2:docs/overview/installation.md`。逐方法去向见[测试迁移清单](../overview/test-migration-1.0.md)。
