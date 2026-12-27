# P7-04 调研

| 依据 | 结论 |
| --- | --- |
| `README.md:1–89`、`llms.txt:1–20`、`docs/overview/architecture.md:99–248` | 旧的坐标、包名、Java 11 前提与模块职责仍是首次使用入口的主要内容。保留目录路径，替换为 Java 21、BOM 与可以直接运行的场景。 |
| `docs/overview/refactor-1.0.md:68–72,151–187`、`nonchain-agent/src/main/java/io/github/nondirectional/nonchain/agent/RunRequest.java:87–94` 与 `StepExecutor.java:20–49` | 运行调度和流式传输独立。`start` 暴露句柄，注册正文或思考增量监听器才选用流式传输，进度监听器只接收元数据。 |
| `docs/overview/test-migration-1.0.csv:383`、旧版 `22c377b:chain/src/test/java/com/non/chain/memory/MessageSerializerTest.java:164–170` | 旧测试把缺失 `llmVisible` 的用户记录默认设为可见。目标应验证导入端识别旧格式并核对独立来源，保留旧输入与方法名。 |
| `22c377b:chain/src/main/java/com/non/chain/memory/MessageSerializer.java:31–65,111–115` 与 `nonchain-agent/src/main/java/io/github/nondirectional/nonchain/agent/TranscriptCodec.java:23–51,111–178` | 旧记录是逐条 JSON，可能含有通知、显式可见性和工具调用。1.0 使用版本化信封和完整工具组验证。旧界面提示和不明字段需单独处理，不能直接拼入会话。 |
| `docs/overview/module-boundaries-1.0.md:90–135`、`examples/integration-tests/README.md` | 跨版本迁移应覆盖实际资源归属、版本追加、操作回执、检索来源与隔离。已有综合验收可以用来核对迁移后的业务路径。 |
| 现有 `docs/` 清单与 `v0.11.2:TODO.md` | 32 个 Markdown 页面、1 份历史 CSV。原待办中有多处直接引用已删除的 0.x 源文件。旧记录可以完整地从固定标签回查。 |

## 逐项迁移

按 CSV 行号对照原方法。目标方法由本地和隔离的 JDK 21 报告共同核对。

| 行 | 目标测试 | 行为 |
| --- | --- | --- |
| 383 | `LegacyDataMigrationTest#testDeserializeLegacyJsonDefaultsToLlmVisible` | 主动变更。由导入流程识别旧记录，缺失可见性字段时校验来源，不能静默放行 |

## 实施与验收证据

- 先引入 `LegacyDataMigrationTest`，验证未实现导入时失败。再执行 PRD 的根工程命令，八个方法通过，加入 `AgentOutputChannelsTest` 后九项均通过。在虚拟线程调度并行度 1、2、8 下各复跑二十轮。
- 独立代码副本分别移除归属、来源、未决可见性、标记类型、逐行匹配、重复字段、回执版本、新目标限制和诊断脱敏，共九个故障均被对应断言拒绝。原始工具参数保留为不可信字符串。示例只写入全新内存会话一次，没有生产导入接口。
- 在隔离源码和独立安装目录执行根 `mvn -o -B -ntp clean install`，1,009 项通过。基线 CSV 的第 383 行按完整类名和方法名核对。407 条保留、211 条主动变更覆盖 101 个有报告的套件，另 10 项淘汰。三套 0.x 基线的 628 个来源名称保持不变。
- 仓库外直接从安装与快速开始文档提取 POM 和 Hello 类。Maven 与独立严格编译通过，原问题和改写问题分别输出 4 和“不知道”。运行时依赖树只有 model、core 和 jackson-core。十个命令行应用逐个通过，普通服务调用只连本机临时回环端点。
- 保留原有 32 个 Markdown 入口及固定版本的旧文档、待办回查。34 页从新索引全部可达。11 个完整 Java 示例按相应依赖集严格编译运行，4 个路线图片段补宿主形参后严格编译。修正了 `start` 和增量监听器的分工、示例模型能力配置、工具处理器和资源关闭。检查路线图全部任务和原有五条最终验收标准，未更改目标测试路径或原始来源键。
- 首轮独立评审后对照 `AgentRuntime`、`RunEngine` 和 `SessionCommitTest`，修正 Trace 默认关闭及受信诊断可收到原始异常的说明。对照 `ModelRequest.resolve` 和 `AbstractChatModel.prepare` 区分默认能力校验与基类额外校验。补充 `RunHandle.status()` 的审批中状态与 `SessionKey.of` 的 Agent 来源。
- 第二轮复审指出 Jackson 重编码可能把溢出的浮点数字转为文本。已用隔离副本复现 `1e400` 被接受，改为重编码前检查原始节点类型。新增正文、工具名、参数、调用与回执 ID 五个拒绝样本和字符串 `"Infinity"` 原样保留的正例。补充 Markdown 解析器只提取引用、列表内段落的边界。
- 修复后在新副本核对定向 10 项、11 份故障副本、6 个字段位置的 78 个无效批次与两组有效对照。根、父、覆盖率和安装构建各通过 1,010 项，全部 XML 方法一致，迁移对应的 101 个目标套件共 673 项通过。独立复审通过后，按实际公开类型细化 core 职责、通知通道和压缩工作副本的说明，并将数据类型与示例核验规则补入规范。
