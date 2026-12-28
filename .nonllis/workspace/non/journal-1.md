# Journal - non (Part 1)

> AI development session journal
> Started: 2026-12-22

---



## Session 1: 梳理 Nonchain 现阶段待办
<!-- nonllis:session 1 -->

**Date**: 2026-12-22
**Task**: 12-22-app-todo
**Branch**: `main`

### Summary

根据当前实现和复现结果整理 TODO.md，列出 6 项高优先级修复、13 项中优先级完善、8 项可选扩展和 5 组已完成能力。

### Decisions

- 逐行复核了文档差异，原有方向全部保留，优先处理首次使用、解析丢失和执行结果不一致等问题。将遥测导出和高层 Agent 模式从已完成项中拆出。
- 本轮只整理待办，无代码和契约变更，无需更新规范。既有 .openidea/.gitignore 未纳入提交。
- 两项只读调研覆盖 LLM 与 RAG/存储。验证线程首次离线运行缺少 Surefire 组件，续用原线程完成 JUnit 和运行时检查，主会话全量构建通过。
- dispatch: worker=1(~3m) reviewer=0

### Git Commits

| Hash | Message |
|------|---------|
| `78311c7` | docs: 按优先级整理 Nonchain 待办与验收条件 |

### Testing

- [OK] mvn -B -ntp verify 通过。JDK 21 下 542 项测试成功，无失败、错误或跳过。
- [OK] JUnitCore 直接运行 17 项相关测试通过。临时样本复现图失败时根 span 仍为 ok、状态浅复制共享嵌套列表、关闭 Trace 时上下文窗口由 8192 变为 -1。
- [OK] javac --release 11 复现两个入门示例的编译问题，临时修正后通过。最小解析样本复现 HTML 段落和 Markdown 列表、引用丢失。
- [OK] Markdown 解析校验通过，覆盖原清单 16 个主题，25 个本地链接和锚点均有效。git diff --check 通过。

### Status

[OK] **Completed**


## Session 2: 修复六项高优先级问题
<!-- nonllis:session 2 -->

**Date**: 2026-12-22
**Task**: 12-22-fix-six-priorities
**Branch**: `main`

### Summary

修复两个入门示例、HTML 和 Markdown 正文提取、Agent 上下文窗口、失败运行状态、图快照和步数限制，更新文档及 TODO。

### Decisions

- 图默认最多执行 1000 步，可调高。快照复制常用容器与数组，保留共享引用和环，业务对象按引用传递。记录在 .nonllis/spec/execution.md。
- 首轮独立评审未通过，补修并复验 Agent 记忆失败、HTML 嵌套表格重复及容器数组类型冲突。独立复审通过，另按建议缓存共享数组的类型预判，增量复审通过。
- 分工为正文解析、Agent 与图执行三个实现线程，主线程负责快照、示例、文档和集成验收。未触碰 .openidea/.gitignore。
- dispatch: worker=3(~12m,~13m,~7m) reviewer=3(~90s,~60s,~20s)

### Git Commits

| Hash | Message |
|------|---------|
| `b118988` | fix: 修复首次对话示例、文档正文提取及 Agent 和工作流执行问题 |

### Testing

- [OK] JDK 11 与 21 分别运行 mvn -B -ntp clean verify。每轮 564 项，零失败、零错误、零跳过。
- [OK] javac 11 --release 11 编译两处 QuickStart，运行 README 工作流示例。默认 1000 步拦截、显式 1001 步正常结束。未访问真实模型。
- [OK] 复验段落、列表、引用、链接内块和多维数组。30 层共享子数组及循环用例通过。
- [OK] git diff --check、变更文档本地链接和 TODO 检查通过，保留 21 项中低优先级待办。

### Status

[OK] **Completed**


## Session 3: 发布 0.11.2 版本
<!-- nonllis:session 3 -->

- **Date**: 2026-12-24 · **Task**: 12-24-release-0-11-2 · **Branch**: `main`
- 摘要　发布 nonchain 0.11.2：版本号与文档引用升至 0.11.2，CHANGELOG 记录 0.11.1 后六项修复，发布提交 defcbde 与附注标签 v0.11.2 推送至 origin，并经 GPG 签名部署发布至 Maven Central。
- 提交　`d0f0450fa7ce36ec191350d7f713e13a0e98c328` chore(task): 记录 12-24-release-0-11-2 发布与验收结果
- 验证　mvn -B -ntp clean verify (JDK 21.0.12.1): BUILD SUCCESS - 通过（564 tests / 0 failures / 0 errors / 0 skipped）
- 验证　mvn -B -ntp clean verify (JDK 11.0.32): BUILD SUCCESS - 通过（564 tests / 0 failures / 0 errors / 0 skipped）
- 验证　git diff --check: 无空白错误 - 通过
- 验证　git ls-remote origin: refs/heads/main 与 refs/tags/v0.11.2^{} 均指向 defcbde74e45d4c06cf55de1c058276ab4d99cc2 - 通过
- 验证　mvn -B -ntp deploy -Prelease -DskipTests: BUILD SUCCESS - 通过（GPG 签名 key 2FEEAD2CC667CD69）
- 验证　Central Portal deployment 6671aafa-50eb-474b-bd85-ff35f8c1c650 状态 PUBLISHED - 通过
- 验证　repo1.maven.org chain maven-metadata.xml latest/release=0.11.2，6 个模块 pom/jar/sources/javadoc 与 chain jar.asc 均 HTTP 200 - 通过
- 复核　independent review (acp reviewer runId del_129jef_lhlr (/tmp/acp-delegate/del_129jef_lhlr.out)): 独立只读评审结论：通过（passed）。核实范围：发布提交 defcbde 的 20 个文件（版本号、CHANGELOG、文档引用）与 v0.11.2 标签、推送及 Central 可见性。根 pom 与 6 个子模块版本均为 0.11.2，模块间依赖统一 ${project.version}；CHANGELOG 六条与 b118988 修复及已完成清单逐项对应；23 处文档版本引用同步、无旧版本残留；附注标签 v0.11.2 与远端 main 指向 defcbde；发布提交无 Java 与契约改动，diff --check 干净；JDK 11 与 21 各 564 项测试通过；Central metadata latest/release 为 0.11.2，6 个模块 pom/jar/sources/javadoc 均返回 200，asc 签名 keyid 2FEEAD2CC667CD69。


## Session 4: 记录 Nonchain 1.0 重构方案和分阶段 TODO 清单
<!-- nonllis:session 4 -->

- **Date**: 2026-12-26 · **Task**: 12-26-nonchain-1-0-refactor-roadmap · **Branch**: `main`
- 摘要　在 docs/overview/refactor-1.0.md 保存 Nonchain 1.0 设计和 8 阶段 41 项验收清单，从根目录 TODO.md 提供入口，保留 0.x 维护清单。

| Hash | Message |
|------|---------|
| `503e2e81e86349e8f2ed9e43d13046081860768d` | docs: 明确长期记忆跨租户隔离的验收条件 |
| `49c9adbc096f8c44301a8eaa371f76c1001b7dc3` | docs: 保存 Nonchain 1.0 重构路线图和分阶段 TODO 清单 |

- 验证　用 dd163ff 导出的项目和最终文档在隔离副本执行 mvn -o -B -ntp clean verify，JDK 11.0.32.1、17.0.21.1、21.0.12.1 各 628 项测试全部通过，0 failures / 0 errors / 0 skipped。
- 验证　用 Python MarkdownIt 校验两个文档的本地链接和锚点、8 个阶段、41 个连续编号、10 个示例场景和 5 组验收场景，全部通过。对比原始 TODO 文本和勾选状态无变化。
- 验证　用 Node marked 渲染 GFM，验证 41 个复选框初始均为空，内存试勾第一项后仅该项完成。用 JDK 21 JavacTask.parse 检查 4 段目标 API 片段，语法通过。
- 验证　git diff --cached --check 与 git diff --check dd163ff HEAD 通过，逐文件核对评审时的内容和两笔工作提交，变更限两份文档、PRD 和任务记录。
- 复核　independent review (acp_reviewer /root/roadmap_recheck（终审），/root/roadmap_review（首轮）): 独立只读复审通过。复核路线图、根目录清单入口和任务元数据四个文件。41 项均为空框，原维护清单逐字节保留，33 个链接与锚点通过检查。跨租户同名身份的长期记忆隔离已覆盖清单、设计和验收。核对 JDK 11、17、21 的构建日志及测试报告，各 628 项通过。
- 记录　路线图是 1.0 进度记录，每项验收后再勾选并附证据。仅记录设计，保留现有代码和规范。
- 记录　归档预检识别根目录和 docs 跨层变更，任务由 trivial 升为 normal。采纳首轮评审建议，补充租户间复用相同标识时的记忆隔离，复验和全新独立复审均通过。
- 记录　派发记录为 worker=0，独立只读 reviewer=2（首轮约 63 秒，复审约 57 秒）。
- 待办　后续从 P0-01 开始，为十个目标场景整理最小依赖、调用方式和预期结果。


## Session 5: P0-01 编写 Nonchain 1.0 十个目标场景的 Java API 示例
<!-- nonllis:session 5 -->

- **Date**: 2026-12-26 · **Task**: 12-26-p0-01-target-api-examples · **Branch**: `main`
- 摘要　在 docs/examples/target-api-1.0.md 写出十个 Java 21 目标 API 场景，为路线图逐项链接到示例，并勾选 P0-01。
- 提交　`f295c4cd88bc84b1f2009ae80d62cbc1f852f6d2` docs: 编写 Nonchain 1.0 十个目标场景的 Java API 示例并完成 P0-01
- 验证　JDK 21 JavacTask.parse --release 21 解析 10 段示例通过。javac -proc:none --release 21 -Xlint:all,-serial -Werror 使用同一套临时类型声明检查 10 个片段全部通过。
- 验证　Node marked GFM 和 Python MarkdownIt 渲染及本地链接检查通过。10 个场景、40 项说明、25 个链接、21 个锚点和 10 处场景跳转均已核对。与 d520864 逐行比对，41 项中仅 P0-01 勾选，其他 40 项原样保留。
- 验证　基于 d520864 与两份最终文档的隔离副本执行 mvn -o -B -ntp clean verify，JDK 11.0.32.1、17.0.21.1、21.0.12.1 各 74 个测试套件、628 项测试全部通过，0 failures / 0 errors / 0 skipped。
- 验证　git diff --cached --check 和 git diff --check d520864 HEAD 通过。按文件比对评审与工作提交的内容，五个文件全部一致。
- 复核　independent review (acp_reviewer /root/p0_01_review): 独立只读评审通过。两份文档和三项任务记录均符合批准范围。十个示例的依赖、调用、隐私隔离、授权、预算、审批、工作流和检索来源与路线图一致。复核场景链接、进度、示例与临时签名编译材料、三个 JDK 的构建与测试报告，全部通过。
- 记录　P0-01 记录面向应用开发者的候选签名和可观察行为。现有 Java 代码、依赖和执行规范保持原样。真实 1.0 依赖解析与运行验收留至 P7-01。
- 记录　自检时补齐两位用户各自的新会话、工具步骤输出和预算停止分支，完成语法、类型、文档和三组构建验证。独立评审一次通过，无需评审后修复。
- 记录　派发记录为 worker=0，独立只读 reviewer=1（约 96 秒）。
- 待办　P0-02 对照十个示例确认模块边界，绘制无环依赖图，列明升级 Java 21 和删除旧 API 的影响。


## Session 6: P0-02 确认 Nonchain 1.0 模块边界、依赖图和升级影响
<!-- nonllis:session 6 -->

- **Date**: 2026-12-26 · **Task**: 12-26-p0-02-nonchain-1-0 · **Branch**: `main`
- 摘要　完成 P0-02，记录 12 个模块的依赖图、十个示例的最小组合和 0.x 升级清单。
- 提交　`775725532053cf2f9f895a2642d80686a3d573ea` docs: 确认 Nonchain 1.0 模块边界和升级影响并完成 P0-02
- 验证　Mermaid 10.9.1 在离线 Chromium 渲染通过。Python graphlib 核对 12 个节点、11 条直接边和十个场景的传递依赖通过，8 组反例均被识别。
- 验证　Node marked 和 Python MarkdownIt 校验通过。38 个链接与 32 个锚点有效，路线图仅更新 P0-02 一行。git diff --cached --check 和 git diff --check f0e9d57 HEAD 通过。
- 验证　核对六个旧模块与 35 处公开入口。javac --release 21 的独立样例在 JDK 21 运行，JDK 11、17 按预期拒绝加载，部署边界检查通过。
- 验证　隔离副本 mvn -o -B -ntp clean verify 在 JDK 11、17、21 各 74 个套件、628 项测试全部通过。
- 复核　independent review (acp_reviewer /root/p0_02_review): 独立只读评审通过。六份文件与送审内容一致，模块表、无环图、十个场景、升级影响和路线图链接均通过核对，三个 JDK 的测试报告各 628 项通过。
- 记录　Testkit 直接依赖模型协议，应用组合跨模块行为。1.0 尚未实现，实际依赖树和运行由后续阶段验证，不改现有执行规范。
- 记录　补充自定义扩展与数据影响后复验。派发 worker=0，独立评审 reviewer=1（约 91 秒），首轮通过。
- 记录　用户已授权按路线图自主决策和处理后续 PRD，逐项验收并在本地提交。
- 待办　P0-03 将现有测试按保留行为、主动变更和淘汰旧入口分类，指定迁移位置。


## Session 7: P0-03 分类现有测试并指定 Nonchain 1.0 回归测试位置
<!-- nonllis:session 7 -->

- **Date**: 2026-12-26 · **Task**: 12-26-p0-03-test-migration · **Branch**: `main`
- 摘要　按源码和三组测试报告逐项分类 628 个方法，记录 618 项行为与变更的阶段和目标测试位置，完成 P0-03。
- 提交　`56b19608daf2dc153e313f4e366ad303a5f8c236` docs: 分类 628 个回归测试并完成 P0-03
- 验证　JDK 11、17、21 隔离副本 mvn -o -B -ntp clean verify 各 74 类、628 项全部通过，无跳过。
- 验证　Python CSV、源码和 Surefire XML 逐方法对照通过，456 项保留、162 项变更、10 项淘汰，101 个计划文件。
- 验证　GFM 渲染、29 个链接与 22 个锚点、七文件摘要及 git diff --check 通过。
- 复核　independent review (acp_reviewer /root/p0_03_final（终审），/root/p0_03_recheck（复审），/root/p0_03_review（首轮）): 独立只读终审通过。七份文件、三组 74 类 628 方法的源码与报告、分类去向、复合断言、路线图勾选及 GFM 链接均核验通过。
- 记录　首轮发现授权、子模型调用次数和跨模块断言偏差，逐项修正并复验。复审后修正会话键表述并细化预算断言，全量复验与独立终审通过。
- 记录　清单追溯 0.x 行为，不改变运行契约，无需更新项目规范。
- 记录　派发 worker=0，独立评审 reviewer=3，首轮约 142 秒、复审约 151 秒、终审约 80 秒。
- 待办　P1-01 建立 Java 21 Maven 模块与 BOM，验证独立模型应用的依赖边界。


## Session 8: P1-01 建立 Java 21 模块、BOM 和独立模型应用
<!-- nonllis:session 8 -->

- **Date**: 2026-12-26 · **Task**: 12-26-p1-01-java21-modules · **Branch**: `main`
- 摘要　完成 P1-01，建立 Java 21 独立构建、11 个库与 BOM，通过仅依赖模型接口的外部应用验证运行隔离。
- 提交　`7af5dddb44bb6752e459e7cf6592068c2df45168` build: 建立 Java 21 模块和 BOM 并完成 P1-01
- 验证　独立 mvn -f nonchain-parent/pom.xml clean verify 通过，核心与模型 5 项通过，全部类文件 major 65。
- 验证　JDK 11、17、21 根 mvn -o -B -ntp clean verify 分别通过 628、628、633 项，均无跳过。
- 验证　隔离本地仓库 clean install、仓库外 clean verify dependency:tree、11 个受管坐标和 11 条边核验通过。JDK 17、应用引 Agent 和传递引 workflow 的拒绝测试通过。
- 验证　GFM 拟提交 36 个链接 24 个锚点、索引两行独立暂存、29 文件校验与 git diff --check 通过。
- 复核　independent review (acp_reviewer /root/p1_01_final（终审），/root/p1_01_review（首轮）): 独立只读评审与复审通过。核对 29 份拟提交文件、依赖图与 BOM、Java 版本、模型契约、独立消费与依赖隔离、三套构建、规范及部分暂存边界，确认验收通过。
- 记录　原有六模块在迁移期保留。新父 POM 独立构建 1.0.0-SNAPSHOT，BOM 只管理版本。最小接口使用可取消的批量向量模型与不可变向量，其他 9 个库按后续阶段填充。
- 记录　首轮通过后补充 Java 21 构建和消费规范，准确隔离预存索引改动。重跑三组构建、外部消费和反例，独立复审通过。
- 记录　派发 worker=0，独立评审 reviewer=2，首轮约 73 秒、复审约 69 秒。
- 待办　P1-02 实现不可变模型协议、能力检查和并发配置隔离。


## Session 9: P1-02 实现不可变模型协议与并发请求隔离
<!-- nonllis:session 9 -->

- **Date**: 2026-12-26 · **Task**: 12-26-p1-02-model-protocol · **Branch**: `main`
- 摘要　完成 P1-02，在模型层统一不可变配置、消息、能力、请求、响应和增量接口，验证并发隔离及 11 项旧行为。
- 提交　`0fa949c18dbb729042dade4ba30c2d991cb87a82` feat(model): 实现不可变聊天协议与并发隔离并完成 P1-02
- 验证　mvn -o -B -ntp -f nonchain-parent/pom.xml clean verify 30 项通过，独立模型应用与依赖检查通过。
- 验证　JDK 11、17、21 根 mvn -o -B -ntp clean verify 各通过 628、628、658 项，均无跳过。
- 验证　同步与流式并发重跑 10 次通过，Schema 快照反例、工具分片变异检出及 11 项行为迁移核对通过。
- 验证　javac --release 21 -Xlint:all -Werror 主测试编译、P0 场景 02 离线执行、jdeps、GFM 链接和 git diff --check 均通过。
- 复核　independent review (acp_reviewer /root/p1_02_final（终审），/root/p1_02_recheck（复审），/root/p1_02_review（首轮）): 独立只读终审通过。29 份文件中的不可变配置、请求快照、能力边界、并发隔离、工具增量和 11 项迁移行为均核对通过。三组构建、示例、规范与路线图验收通过。
- 记录　模型用量未知保留为空。请求合并只填缺省项，角色转换后检查多系统能力。模型层保持无厂商依赖。
- 记录　修复调用方 Map 保存回调并改写 Schema 的快照漏洞，补充字面值分片断言和多系统能力门禁。反例先复现再全量复验，复审通过后沉淀规范，再次复验和终审通过。
- 记录　派发 worker=0，独立评审 reviewer=3，首轮约 103 秒、复审约 79 秒、终审约 75 秒。
- 待办　P1-03 实现脚本化模型、假工具与事件断言。


## Session 10: P1-03 建立离线模型脚本、假工具和事件断言
<!-- nonllis:session 10 -->

- **Date**: 2026-12-26 · **Task**: 12-26-p1-03-testkit · **Branch**: `main`
- 摘要　完成 P1-03，提供按顺序领取步骤的脚本模型、假工具与通用事件断言，支持离线验证多轮调用和异常。
- 提交　`dce890467b301954463f2a513e89f56762fdd01d` feat(testkit): 支持离线模型脚本和假工具并完成 P1-03
- 验证　独立 mvn -o -B -ntp -f nonchain-parent/pom.xml clean verify 39 项通过，Testkit 9 项，三次交错调用重复 10 次通过。
- 验证　JDK 11、17、21 根 mvn -o -B -ntp clean verify 分别通过 628、628、667 项，均无跳过。
- 验证　javac --release 21 -Xlint:all -Werror 主测试编译、示例独立运行、jdeps 和依赖图检查通过。
- 验证　GFM 35 个链接与 21 个锚点、git diff --check 和 16 个文件摘要均通过。
- 复核　independent review (acp_reviewer /root/p1_03_final（终审），/root/p1_03_review（首轮）): 独立只读终审通过。核对 16 份文件中的模型脚本、工具配对、事件断言、交错调用、用量和快照，三套构建、依赖检查与文档验收通过。
- 记录　脚本领取和调用记录在锁内，用户函数和监听器在锁外。假工具只承担测试侧配对，授权与实际执行留给 P3。
- 记录　发现传递依赖掩盖了 Testkit 对 core 类型的直接引用，将检查封装为 ModelRequest.throwIfCancelled()，实际字节码仅直接引用 java.base 和模型模块。增加规范并重新验证。
- 记录　派发 worker=0，独立评审 reviewer=2，初审约 66 秒、终审约 65 秒。
- 待办　P1-04 迁移 OpenAI 兼容、DashScope、vLLM 适配并运行本地模拟端点测试。


## Session 11: P1-04 迁移 OpenAI 兼容、DashScope 和 vLLM 适配
<!-- nonllis:session 11 -->

- **Date**: 2026-12-26 · **Task**: 12-26-p1-04-openai-adapters · **Branch**: `main`
- 摘要　迁移 OpenAI 兼容、DashScope 和 vLLM 的对话、向量及评分协议，验证多模态、工具分片和传输边界，勾选 P1-04。
- 提交　`1a89657c4912e14140c4204a494fe5f1bcbf864e` feat(openai): 迁移兼容端点、流式工具和向量评分并完成 P1-04
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 通过，68 项全过，含 27 项适配器测试。
- 验证　JDK 11、17、21 隔离根 mvn -o clean verify 通过，分别 628、628、696 项全部运行。
- 验证　javac --release 21 -Xlint:all -Werror、jdeps、BOM 独立消费、依赖正反例和三次独立 JVM 示例退出检查通过。
- 验证　19 条旧行为核对、场景 01 与 README 编译及回环验证、四类协议探针、44 个文档链接、22 个锚点及 git diff --check 通过。
- 复核　independent review (acp_reviewer /root/p1_04_final（终审），/root/p1_04_verify、/root/p1_04_validation、/root/p1_04_recheck、/root/p1_04_review): 独立只读终审通过。28 份文件、三类端点同步与流式协议、工具分片、隐私及客户端所有权、向量、评分、19 条迁移映射、依赖、文档和三套构建均验收通过。
- 记录　默认自建 SDK 客户端显式关闭内容日志、重定向和重试，使用单次发送的请求体；借用客户端由宿主管理。测试均使用回环合成数据。
- 记录　前三次评审查出 SDK 调试日志、工具参数与类型、嵌套空值、截断向量、503 重发与跨地址重定向。主会话逐一复现并修复，每轮完成全量复验与独立复审。补充逐字段增量断言和规范后通过独立终审。
- 记录　派发 worker=0，独立 reviewer=5，各约 138、149、199、136、134 秒。
- 待办　P1-05 从 Java 记录生成 Schema，区分响应解析和字段校验。


## Session 12: P1-05 从 Java 记录生成 Schema 并校验模型输出
<!-- nonllis:session 12 -->

- **Date**: 2026-12-26 · **Task**: 12-26-p1-05-structured-output · **Branch**: `main`
- 摘要　从 Java 记录生成严格 Schema，校验结构化输出并区分能力、JSON 解析与字段异常，勾选 P1-05。
- 提交　`181ad64f5f77ef59c3f907517ad07d604f825f4e` feat(model): 从记录生成 Schema 并校验结构化输出，完成 P1-05
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 85 项通过。JDK 11、17、21 隔离根 mvn -o clean verify 各 628、628、713 项全部通过。
- 验证　StructuredOutputTest 在隔离目录运行 10 轮通过，MatrixProbe 复现与修复后验证通过。
- 验证　场景 03 和模型 README 两个示例原样编译执行、HTTP/SSE 回环、BOM 外部消费正反例和独立 JVM 三次运行通过。
- 验证　javac --release 21 -Xlint:all -Werror、jdeps 及 --api-only、51 个文档链接和 git diff --check 通过。
- 复核　independent review (acp_reviewer /root/p1_05_final（终审），/root/p1_05_recheck、/root/p1_05_review): 独立只读终审通过。清单 23 份文件、记录与泛型数组推导、语法及字段分支、请求隔离、能力、并发、示例、依赖、规范和三套根构建均验收通过。
- 记录　仅引入 Jackson Core，使用同一组记录组件生成 Schema 和绑定值。先读完 JSON，字段诊断仅使用声明路径。
- 记录　首轮查出 GenericArrayType 组合缺口，回环以外的 MatrixProbe 重现后修复，并扩展到多层泛型与数组，复测及独立复审通过。规范更新后再次全量验证与终审。
- 记录　派发 worker=0，独立 reviewer=3，分别约 89、82 和 99 秒。
- 待办　P2-01 拆分共享 Agent 定义、运行时、会话、运行和步骤，验证并发隔离。


## Session 13: P2-01 拆分共享定义与单次运行
<!-- nonllis:session 13 -->

- **Date**: 2026-12-26 · **Task**: 12-26-p2-01-agent-run-isolation · **Branch**: `main`
- 摘要　建立可共享的 AgentSpec 与 AgentRuntime，运行 ID、身份、会话快照、单步结果按请求隔离，勾选 P2-01。
- 提交　`dc4e64f501aaf39009f8b8591f35cc4a34ac49d2` feat(agent): 拆分共享定义与单次运行并完成 P2-01
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 102 项通过，JDK 11/17/21 隔离根 mvn -o clean verify 各 628、628、730 项通过，均零跳过。
- 验证　mvn -o -pl chain -Dtest='Agent*Test,Graph*Test,State*Test' test 116 项通过，RunIsolationTest 隔离重跑 10 轮 30 项通过。
- 验证　GuardProbe 六种反例全部零发送，javac --release 21 -Xlint:all -Werror、jdeps、独立 BOM 消费、示例编译执行、文档链接与 git diff --check 通过。
- 复核　independent review (acp_reviewer /root/p2_01_final（终审），/root/p2_01_boundaries、/root/p2_01_verify、/root/p2_01_recheck、/root/p2_01_review): 独立只读终审通过。核对 28 份文件、共享定义、单轮执行与会话归属、并发隔离、请求能力与隐私约束、规范和构建记录，均验收通过。
- 记录　前三次独立评审指出自定义模型可以绕过准备逻辑、公开能力与规范化后的能力校验。逐次复现、修复并全量复验。对准备前后的请求分别校验模型配置和公开能力，锁定私密标记、取消信号与工具范围。复审通过后写入 1.0 规范，再次全量复验并终审。
- 记录　派发 worker=0，独立 reviewer=5，分别约 108、104、75、101、125 秒。
- 待办　P2-02 统一同步与流式循环，增加模型调用计数断言与唯一终态验证。


## Session 14: P2-02 统一同步和流式运行循环
<!-- nonllis:session 14 -->

- **Date**: 2026-12-26 · **Task**: 12-26-p2-02-run-loop · **Branch**: `main`
- 摘要　统一 Agent 同步与流式运行循环，提供有限收尾、调用次数配额、动作配对和唯一终态，迁移 15 项行为并勾选 P2-02。
- 提交　`1a0be4d23995f32e605873cfe23ceb127f0b0d13` feat(agent): 统一同步与流式循环和唯一终态，完成 P2-02
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 124 项通过，JDK 11/17/21 隔离根 mvn -o clean verify 各 628、628、752 项通过，均零跳过。
- 验证　mvn -o -pl chain -Dtest='Agent*Test,Graph*Test,State*Test' test 116 项通过，RunIsolationTest 10 轮、RunLoopTest/RunTerminationTest/RunIsolationTest 组合 5 轮通过。
- 验证　六种 GuardProbe 反例零发送，LoopStress 1200 任务共 2000 次模型分发通过，javac --release 21 -Xlint:all -Werror、jdeps、两段 README 示例、迁移清单与 git diff --check 通过。
- 复核　independent review (acp_reviewer /root/p2_02_final（终审），/root/p2_02_budget、/root/p2_02_recheck、/root/p2_02_review): 独立只读终审通过。核对 22 份文件、同步与流式统一循环、有限收尾、配额、用量、私密诊断、工具配对、唯一终态、15 项迁移与构建记录，均验收通过。
- 记录　首审复现能力撤回后继续分发及空答后取消丢失部分正文的问题。改为每轮准备前后复核两处声明，仅成功时以空答替代旧正文。后续复现并修复零配额时模型元数据异常覆盖终态和配置异常丢失窗口的问题。每次全量复验并独立复审，沉淀规则后再次复验终审。
- 记录　步骤保存结构化工具动作，未发现的工具只返回固定拒绝码。生产注册与授权留在 P3。模型调用次数配额独立于 P4-05 Token 窗口预算。
- 记录　派发 worker=0，独立 reviewer=4，分别约 113、106、138、116 秒。
- 待办　P2-03 通过 RunHandle 支持运行进度、等待、状态、转向与取消。


## Session 15: P2-03 通过 RunHandle 控制单次运行
<!-- nonllis:session 15 -->

- **Date**: 2026-12-26 · **Task**: 12-26-p2-03-run-handle · **Branch**: `main`
- 摘要　增加 Java 21 虚拟线程启动和 RunHandle，支持查询、补发、订阅、等待、转向与协作式取消，勾选 P2-03。
- 提交　`48647a454a9d45f43a44c493b3469c1f33274320` feat(agent): 支持运行进度订阅、等待、取消和转向，完成 P2-03
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 142 项通过，JDK 11/17/21 隔离根 mvn -o clean verify 分别 628、628、770 项通过，均零跳过。
- 验证　mvn -o -pl chain -Dtest='Agent*Test,Graph*Test,State*Test' test 116 项通过。RunHandleTest 10 轮、RunHandleTest/RunTerminationTest/RunIsolationTest 联合 8 轮通过。
- 验证　六种 GuardProbe 反例零发送，LoopStress 和 AsyncStress 各 1200 次运行、2000 次模型请求通过，javac --release 21 -Xlint:all -Werror、jdeps、三段 README 示例、迁移清单、文档与 git diff --check 通过。
- 复核　independent review (acp_reviewer /root/p2_03_final（终审），/root/p2_03_recheck、/root/p2_03_review): 独立只读终审通过。核对 19 份文件、句柄生命周期、订阅补发、终态交付、控制竞态、并发隔离和构建记录，均验收通过。
- 记录　自主复现并修复宿主信号读到一半取消未及时生效、模型异常覆盖取消的问题。首审发现订阅者断言错误会阻断健康订阅，逐回调隔离后复验通过。复审建议的外部取消后仍可转向问题也已复现并修复。补规范后全量复验并终审通过。
- 记录　单次运行独立持有控制状态，保留同步入口并复用同一循环。清单第 112 行已用两个顶层运行验证，父子运行待 P5 复核。
- 记录　派发 worker=0，独立 reviewer=3，分别约 132、145、125 秒。
- 待办　P2-04 分开正文、进度和 Trace，默认只允许元数据并验证私密边界。


## Session 16: P2-04 分开正文、运行事件和 Trace
<!-- nonllis:session 16 -->

- **Date**: 2026-12-26 · **Task**: 12-26-p2-04-run-tracing · **Branch**: `main`
- 摘要　完成运行事件、正文、思考与通知分流，接入按会话隔离的 TraceStore、分级录制与 JSON 往返。迁移 43 条旧行为，勾选 P2-04。
- 提交　`bf0bb028dfdf2fe7d6a80e9a9f73f5b07c078e77` feat(agent): 分离运行事件与分级 Trace 并完成 P2-04
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 185 项通过，JDK 11/17/21 隔离根 mvn -o clean verify 各 628、628、813 项通过，零跳过。
- 验证　旧 Agent*Test、Graph*Test、State*Test 116 项通过，12 组 64 项重跑 6 轮、ToolTraceTest 重跑 10 轮通过。同步、异步、录制各 1200 次并发运行及 2400 次越权查询拒绝验证通过。
- 验证　javac --release 21 -Xlint:all -Werror、jdeps、BOM 外部消费与负例、4 段示例、6 项发送守卫、超长字段探针、43 项迁移和 git diff --check 通过。
- 复核　independent review (acp_reviewer /root/p2_04_resumed_final（终审），/root/p2_04_final，/root/p2_04_signal_review、/root/p2_04_events_review、/root/p2_04_cancel_review、/root/p2_04_recheck、/root/p2_04_review): 独立只读终审通过。核对 42 份文件、事件分流、录制权限、追踪隔离、终态一致性、编解码、回归与构建证据及新增规范，均验收通过。
- 记录　默认关闭遥测，私密请求与未授权请求只允许元数据。恢复嵌套及跨线程作用域，按原始角色脱敏，限制 JSON 读写长度，策略异常或超限时保留元数据。
- 记录　复现并修复模型与工具返回时信号复位、信号读取出错后漏记已完成结果和误执行后续动作。每轮修复后全量复验并重新独立评审，补充规范后，另行修复异步工作异常收尾时根作用域缺失，更新通知通道迁移说明，重新验证。
- 记录　派发 worker=0，独立 reviewer=8，依次约 175、131、135、142、142、140、76、109 秒。第 7 轮随主会话中断，未沿用其结论，恢复后重新按清单核实并独立终审。
- 待办　P2-05 线程池与客户端所有权，验证运行结束后宿主可继续复用资源。


## Session 17: P2-05 明确线程池与客户端所有权
<!-- nonllis:session 17 -->

- **Date**: 2026-12-26 · **Task**: 12-26-p2-05-resource-ownership · **Branch**: `main`
- 摘要　明确共享模型、客户端、执行器与存储的宿主所有权，支持借用执行器、限制异步运行数和幂等关闭。验收后勾选 P2-05。
- 提交　`f18efd5790698096008b3b7a413f77c3ee56dbbc` feat(agent): 明确共享资源所有权并限制异步运行，完成 P2-05
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 195 项通过。JDK 11、17、21 隔离根 mvn -o clean verify 各 628、628、823 项通过，零跳过。
- 验证　ResourceOwnershipTest 10 项重跑 10 轮、六组 61 项重跑 6 轮和旧执行路径 116 项通过。8,000 次并发启动与关闭、同步异步及录制各 1200 次压力验证通过。
- 验证　ProviderBoundaryTest 8 项及实际 SDK 客户端跨两个运行时六次回环访问通过。javac --release 21 -Xlint:all -Werror、jdeps、五段示例、文档链接、迁移表第 175 行与 git diff --check 通过。
- 复核　independent review (acp_reviewer /root/p2_05_final（终审），/root/p2_05_recheck、/root/p2_05_review): 独立只读终审通过。13 份文件、宿主资源所有权、运行时关闭行为、异步准入顺序、作用域恢复、示例、迁移及测试证据均验收通过。
- 记录　异步上限默认 128，排队任务计入名额。已接收任务继续，宿主负责收齐句柄、等待和释放共享资源。拒绝提交不返回句柄。
- 记录　首审发现先释放名额会让上一条句柄仍显示 RUNNING。修复为写入终态、释放名额、交付事件。复审通过后补充提交返回与关闭交错测试，更新规范和示例，完整复验并独立终审。
- 记录　派发 worker=0，独立 reviewer=3，依次约 120、79、87 秒。
- 待办　P3-01 统一工具定义与注解入口，验证生成等价 Schema 和宿主上下文注入。


## Session 18: P3-01 统一强类型与注解工具定义
<!-- nonllis:session 18 -->

- **Date**: 2026-12-26 · **Task**: 12-26-p3-01-tool-definitions · **Branch**: `main`
- 摘要　统一 Tool.define 和 @ToolDef，接入不可变目录与 AgentSpec，按业务记录生成 Schema 并绑定参数，保持宿主上下文独立。核对迁移清单后勾选 P3-01。
- 提交　`0eab71f1366155e8a0b95d6a504078c4b21cac8d` feat(agent): 统一强类型与注解工具定义，完成 P3-01
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 211 项通过。JDK 11、17、21 隔离根 mvn -o clean verify 各 628、628、839 项通过，零跳过。
- 验证　ToolSchemaTest 9 项重跑 8 轮，八组 72 项重跑 6 轮，旧执行路径 116 项通过。1200 个虚拟线程 2400 次参数解析、同步异步与录制各 1200 次、8000 次并发启动和关闭通过。倒序数组、列表两个变异均被捕获。
- 验证　javac --release 21 -Xlint:all -Werror、jdeps、六例请求守卫、BOM 独立消费与反例、Agent 与模型示例、文档及 git diff --check 通过。核对全部 628 个来源键与本项 9 条迁移通过。
- 复核　independent review (acp_reviewer /root/p3_01_privacy_final（终审），/root/p3_01_final，/root/p3_01_integer_review、/root/p3_01_recheck、/root/p3_01_review): 独立只读终审通过。核对 20 份文件、工具定义与注解、宿主注入、整数约束、迁移清单、回归与构建记录，均验收通过。
- 记录　模型层复用字段树和严格 JSON，工具模式支持集合、可选字段和动态映射。目录不提供公开执行入口。
- 记录　首审发现有序集合的回归断言不足，改为核对元素及顺序。复审发现旧整数列表曾声明 number，按用户授权保留严格的 integer 限制，修订第 461 行为主动变更，汇总 455 保留、163 主动变更、10 淘汰。补充严格编译凭据，复审通过后沉淀规范、全量复验再终审。
- 记录　终审提示集合去重可能泄漏宿主记录异常。用合成数据复现后，统一净化业务记录的 hashCode 与 equals 异常，只留下字段路径。补测试与规范、复验并再次独立评审。
- 记录　派发 worker=0，独立 reviewer=5，依次约 137、101、188、91、79 秒。第三次含对补充编译凭据的只读核对。
- 待办　P3-02 接入宿主资源、按轮发现和调用授权，验证撤权、目标约束与隐私。


## Session 19: P3-02 宿主资源与每轮工具授权
<!-- nonllis:session 19 -->

- **Date**: 2026-12-26 · **Task**: 12-26-p3-02-tool-authorization · **Branch**: `main`
- 摘要　P3-02 完成按轮工具发现、具体目标授权、宿主资源隔离和实际参数复核，支持安全的工具结果与拒绝事件，核对 11 条迁移并更新路线图。
- 提交　`ea9cdda4608f69ba9e3dcc108e4e7094732dca12` feat(agent): 接入宿主资源和按轮工具授权，完成 P3-02
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 239 项通过。隔离根 JDK 11、17、21 分别执行 mvn -o clean verify，628、628、867 项通过，零跳过。
- 验证　旧 Agent*Test、Graph*Test、State*Test 116 项通过，工具与隐私等 70 项重跑五轮通过。验证 1,200 次同名会话调用、600 次授权和 600 次拒绝，2,400 次参数绑定、8,000 次并发启停、同步、异步与录制各 1,200 次。
- 验证　javac --release 21 -Xlint:all -Werror、jdeps、7 段 Agent 示例、6 例请求发送守卫、资源序列化、BOM 独立消费与负例、628 个旧用例键和本项 11 条迁移、git diff --check 通过。360 个临界数值和 127 到 130 层嵌套探针通过。
- 复核　independent review (acp_reviewer /root/p302_final（终审），/root/p302_projection_review、/root/p302_resume_review): 独立只读终审通过。32 份文件、按轮发现、授权与资源隔离、隐私、JSON 读写、规范、11 条迁移以及构建回归证据均验收通过。
- 记录　接续上一会话未提交的 P3-02 代码并重做验证与独立评审。宿主以类型键传入资源，发现权限、具体目标、原始与实际参数共同决定调用。不可凭映射相等跳过实际字段的校验。
- 记录　初审期间复现最内层空容器能多写一层以及大数被二次解析误拒。补两条失败回归后，改为按声明字段直接生成不可变视图并共用容器深度上限。复验和独立复审通过后写入规范，重新验证及终审。
- 记录　接续后派发 worker=0，独立 reviewer=3，分别约 163、89、98 秒。
- 待办　P3-03 对普通执行结果提供有序拦截，验证拒绝不可改写和业务文字不会触发拒绝。


## Session 20: P3-03 统一工具校验、拦截与结构化结果
<!-- nonllis:session 20 -->

- **Date**: 2026-12-26 · **Task**: 12-26-p3-03-tool-interceptors · **Branch**: `main`
- 摘要　完成 P3-03 的参数校验与有序前后置拦截，区分可变换的执行结果和不可改写的拒绝与取消，验收 17 条迁移及 P3-02 两个延后断言。
- 提交　`ec8ca6c2731337d5ee1fcc834c33fb6bf6add33c` feat(agent): 统一工具拦截与结构化结果，完成 P3-03
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 256 项通过。隔离根 JDK 11、17、21 的 mvn -o clean verify 分别 628、628、884 项通过，零跳过。
- 验证　mvn -o -pl chain -Dtest='Agent*Test,Graph*Test,State*Test' test 116 项通过，工具与事件隐私 87 项五轮通过。InterceptorProbe 的 1200 次并发运行与 6000 个动作计数及隔离通过。
- 验证　javac --release 21 -Xlint:all -Werror、jdeps、BOM 外部消费、8 段示例、628 个来源、17 条迁移、两种编译约束、两项变异检测和 git diff --check 通过。
- 复核　independent review (acp_reviewer /root/p303_final（终审），/root/p303_cancellation_review、/root/p303_review): 独立只读终审通过。核对 15 份文件、工具拦截与结果类型、授权与运行终态、隐私、迁移、规范及构建回归证据，均验收通过。
- 记录　前置检查按注册顺序短路，后置仅接受成功和普通失败。授权及取消在回调后重新核对。授权失败、拦截异常或取消不交付中间正文。
- 记录　首审发现已取消的独立 Future 可通过拦截器抛出的 CancellationException 误取消整次运行。用两个调用复现并补失败测试，准备回调与前后置均改为核对当前运行的真实信号。六种组合回归通过。
- 记录　复审后将回调异常边界写进规范，增加最后一次后置回调撤权测试，故意移除末次授权检查的变异被检测。全量复验和独立终审通过。
- 记录　派发 worker=0，独立 reviewer=3，分别约 84、63、81 秒。
- 待办　P3-04 在同一分发路径支持有上限的并行工具，完成顺序不改变回填顺序。


## Session 21: P3-04 统一串行与并行工具调度
<!-- nonllis:session 21 -->

- **Date**: 2026-12-26 · **Task**: 12-26-p3-04-parallel-tools · **Branch**: `main`
- 摘要　完成 P3-04。串行和有界并行共用逐项授权与执行入口，按模型原位置回填。处理了逐项失败、撤权、信号异常、追踪归属和自等待，核对五条迁移。
- 提交　`6c654deb39e58af6ca60a2b1bce474df2ba67e20` feat(agent): 支持有界并行工具调度和顺序回填，完成 P3-04
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 270 项通过。隔离根 JDK 11、17、21 各执行 mvn -o clean verify，628、628、898 项通过，零跳过。
- 验证　旧执行 Agent*Test、Graph*Test、State*Test 116 项通过，聚焦工具与运行、事件、追踪 124 项五轮通过。ParallelStress 1200 组 6000 动作及 ParallelStopProbe 1200 轮故障均通过，虚拟线程调度并行度 1、2、8 下复跑通过。
- 验证　javac --release 21 -Xlint:all -Werror、jdeps、BOM 与外部消费、9 段示例、628 个迁移来源、5 项迁移、3 项变异检测和 git diff --check 通过。
- 复核　independent review (acp_reviewer /root/p304_final（终审），/root/p304_signal_review、/root/p304_stop_review、/root/p304_review): 独立终审通过。核对 19 份文件、并行上限与配对、权限、运行终态、追踪与事件、宿主线程、规范和迁移，构建与验收均通过。
- 记录　每组默认串行，显式并行时在独立虚拟线程按空位补充任务。监听器排空其他工具通知时隐藏本项追踪位置。
- 记录　首审发现框架先读到一次性信号故障后在途处理器可能不退出，复审发现处理器先读到故障时可能继续执行。两项均先复现再修复。统一在共享信号入口记住故障，在途处理器协作停止，成功项不回滚，终态仍为 FAILED。工作线程致命退出前也要通知同伴停止。
- 记录　1200 轮信号源故障中 600 轮由框架先读、600 轮由处理器先读。1000 轮同伴读到停止，200 轮显式抛出取消异常仍保留故障。故意改写并行上限、原序配对及停止信号传播都会被检测。
- 记录　派发 worker=0，独立 reviewer=4，分别约 99、84、115、96 秒。
- 待办　P3-05 迁移 Skill 的发现、加载、整组结果后的指令注入和运行间隔离。
- 待办　终审的 P3 措辞建议随下一项事件规范更新处理，明确同一订阅串行回调但线程可变。


## Session 22: P3-05 迁移 Skill 发现、按需激活与运行内注入
<!-- nonllis:session 22 -->

- **Date**: 2026-12-26 · **Task**: 12-26-p3-05-skill-activation · **Branch**: `main`
- 摘要　完成 P3-05 的 Skill 目录、按需加载、双重授权和运行内注入。混合工具按原位置组装，支持系统与用户角色和能力降级。核对 25 条迁移并更新清单。
- 提交　`d43e02afa0f142a0de381040616508c91d24e22e` feat(agent): 接入 Skill 发现、激活和运行内注入，完成 P3-05
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 290 项通过。隔离根 JDK 11、17、21 各执行 mvn -o clean verify，628、628、918 项通过，零跳过。
- 验证　旧执行 Agent*Test、Graph*Test、State*Test 116 项通过，聚焦 Skill、工具、运行、追踪 132 项五轮通过。SkillStress 同会话名 1200 用户、600 个独立正文、600 次拒绝以及隔离验证通过。
- 验证　严格 javac --release 21 -Xlint:all -Werror、jdeps、BOM 与外部消费、10 段示例、628 个迁移来源及汇总、25 项迁移、9 项变异检测和 git diff --check 通过。
- 复核　independent review (acp_reviewer /root/p305_final（终审），/root/p305_recheck、/root/p305_review): 独立终审通过。核对 24 份文件、Skill 发现与注入、双重权限和模型能力、事件和追踪、规范、25 项迁移及完整构建证据，验收通过。
- 记录　激活仅对当前运行有效。指令按完整回填组的末尾定位，事件仅含运行 ID、步骤和原位置。保留五项命名冲突的异常类型及名称。迁移表第 71 和 150 行改为主动变更，登记事件隐私与拒绝回执的变化。
- 记录　初审指出准备期间单独撤回发现权限或多系统消息能力仍可能多发一次请求。补失败测试后在加载前后与组装和发送前复核原调用和发现权限。即使只有一条系统角色 Skill，也复查模型配置与公开能力。
- 记录　变异测试揭示重新授权后缺失本轮发现约束的覆盖缺口。新增先隐藏后放行的回归并验证。规范明确订阅按序串行，回调线程可以变化。加载期间撤权只能阻止交付，不要求撤销已发生的读取。
- 记录　派发 worker=0，独立 reviewer=3，分别约 133、111、86 秒。补充 JVM 属性输出并验证 1、2、8 三种调度并行度。
- 待办　P4-01 按完整的会话键加载历史，验证同名会话并发隔离。


## Session 23: P4-01 按会话完整归属加载与隔离历史
<!-- nonllis:session 23 -->

- **Date**: 2026-12-26 · **Task**: 12-26-p4-01-session-scope · **Branch**: `main`
- 摘要　完成 P4-01 的四元归属会话读取与内存存储。按版本填入和清空，准入后一次性加载，验证多用户同名会话、并发和加载故障。核对 17 项迁移。
- 提交　`2ec5dcd2ff029d1e6cffc548d2962d5e83b3428a` feat(agent): 按完整归属加载并隔离会话历史，完成 P4-01
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 304 项通过。隔离根 JDK 11、17、21 各执行 mvn -o clean verify，628、628、932 项通过，零跳过。
- 验证　旧 Agent、Graph、State 116 项通过。会话、宿主资源、运行与工具等 151 项五轮通过。SessionStress 在虚拟线程并行度 1、2、8 下各验证 1200 个身份、6 个租户、同名会话和 Trace 隔离。
- 验证　严格 javac --release 21 -Xlint:all -Werror、jdeps、BOM、外部消费与负例、11 个示例、628 个迁移来源与汇总、9 种变异检测、git diff --check 通过。
- 复核　independent review (acp_reviewer /root/p401_final（终审）、/root/p401_recheck（复审）、/root/p401_review（初审）): 独立只读终审通过。核对 21 文件、归属与身份引用、版本及工具组、一次加载、并发隔离、隐私和唯一终态、17 项迁移、验证与规范，均验收通过。
- 记录　会话存储默认关闭。内存存储保留清空后的递增版本，防止旧快照恢复已清理内容。历史和准备后的请求复用完整工具组校验。迁移表第 358 和 394 行标为主动变更，明确列表只读、显式复制后可编辑。
- 记录　初审发现在复用同值身份快照时授权可能拿到上次的身份对象，非致命读入错误也可能绕过同步终态。两条新测试均先复现，改为保留本次宿主键并隔离非致命故障，补齐私密、异步、取消、虚拟机错误和诊断回归。
- 记录　首次审查不通过的两项问题经复现修复并复验，复审与补充规范后的终审均通过。派发 worker=0，独立 reviewer=3，分别约 99、70、69 秒。
- 待办　P4-02 按版本一次性提交本次真实交互，验证并发冲突和成功终态发布顺序。


## Session 24: P4-02 以版本保护批量提交会话并验证持久化格式
<!-- nonllis:session 24 -->

- **Date**: 2026-12-26 · **Task**: 12-26-p4-02-session-commit · **Branch**: `main`
- 摘要　完成 P4-02 的版本化单批会话提交和交互编解码。确认写入后才发布成功，冲突与不确定写入分开报告，不重放请求。旧历史正文不交给后续请求的录制策略。迁移 19 项。
- 提交　`8b374bb8a2ebb5b6f3a59a28551a0718954ca785` feat(agent): 按版本提交真实交互并确认成功终态，完成 P4-02
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 323 项通过，隔离根 JDK 11、17、21 分别执行 mvn -o clean verify 628、628、951 项通过，零跳过。
- 验证　旧 Agent、Graph、State 116 项通过。会话、编解码、运行与工具等 171 项五轮通过。虚拟线程并行度 1、2、8 各验证 1200 个请求竞争 600 个键，600 提交、600 冲突、无重放。
- 验证　严格 javac --release 21 -Xlint:all -Werror、jdeps、BOM 独立消费及负例、12 个示例、628 个迁移来源与汇总、11 种变异、两千万字符边界、5000 组 UTF-8 持久化往返和 git diff --check 通过。
- 复核　independent review (acp_reviewer /root/p402_final（终审）、/root/p402_recheck（复审）、/root/p402_review（初审）): 独立终审通过。核对 23 项文件、写入版本和时序、交互与录制边界、模型与处理器次数、持久化格式、迁移和验证结果，全部通过。
- 记录　接受答案后先关闭控制，再按读取的版本一次提交本次真实交互。收到下一版本回执才成功。存储丢失回执时不能推断回滚，不自动重试。版本耗尽时不启动业务调用。录制按来源排除旧历史和临时提示。
- 记录　保留 URL 图片引用和内联媒体字节。迁移表 374–376 行要求显式版本，旧数据按来源和可见性单独迁移。独立 UTF-8 往返发现孤立的 UTF-16 代理项被替换，调整公共 JSON 写入后原样读回并增加测试。
- 记录　初审要求显式证明提交故障时的处理器次数。原有纯文本矩阵放过了重复调用变体，补入真实计数工具后检出两次调用。正常实现逐一验证同步与流式、开启与关闭 Trace 的两步模型调用、一次工具和一次写入。
- 记录　初审指出计数覆盖缺口，补回归和变异验证、复验并通过复审，补充规范后全量复验与终审通过。派发 worker=0，独立 reviewer=3，分别约 110、97、78 秒。
- 待办　P4-03 记录外部操作状态和幂等标识，验证超限与写入冲突不重复执行处理器。


## Session 25: P4-03 保留外部工具操作状态与幂等标识
<!-- nonllis:session 25 -->

- **Date**: 2026-12-26 · **Task**: 12-26-p4-03-tool-effects · **Branch**: `main`
- 摘要　完成 P4-03 的外部操作声明、幂等标识和宿主记录。结果保留处理器是否已启动、正常返回或结果未知，独立于输出处理和会话提交。并行工具后额度用尽或会话冲突均无自动重放。
- 提交　`8bd3e06bfbf3fe78f016c9734cdaab2d785b5fbc` feat(agent): 记录外部操作状态与幂等标识，完成 P4-03
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 346 项通过。隔离根 JDK 11、17、21 分别执行 mvn -o clean verify 628、628、974 项通过，零跳过。
- 验证　旧 Agent、Graph、State 116 项通过。外部操作、会话、运行和工具等 233 项五轮通过。虚拟线程调度并行度 1、2、8 各验证 1200 请求、2400 条操作和七项屏障回归各 250 轮，工具并行上限 2。
- 验证　严格 javac --release 21 -Xlint:all -Werror、jdeps、BOM 独立消费及负例、13 个示例、628 项迁移来源及汇总、20 种变异和 git diff --check 通过。
- 复核　independent review (acp_reviewer /root/p403_gate（终审）、/root/p403_signals（复审）、/root/p403_peer（一次性信号核查）、/root/p403_cancel_final（并行复核）、/root/p403_final（组合复核）、/root/p403_recheck（复审）、/root/p403_review（初审）): 独立终审通过。核对 25 项文件、操作记录及标识、授权复核、同伴停止、计数和恢复语义、隐私和验证结果，验收通过。
- 记录　声明外部操作后在处理器之前记录 PENDING，返回后先记 RETURNED，再格式化与交付。处理器抛错记 UNKNOWN，开始被拦截记 NOT_STARTED。实际核对外部业务结果和持久存储由宿主承担。
- 记录　初审后复现了撤权后仍交付成功和宿主信号阻塞导致排队处理器补位执行。改为终结记录和格式化后均重新检查，结果未知时先让同伴停止再读取真实取消。运行、步骤和位置从事件可见，改独立随机标识，按位置拒绝重复。
- 记录　迁移表第 95 行先用模型调用额度验证并行工具后不再发送和不提交局部历史。P4-05 增加实际 Token 估算复验。
- 记录　进一步复现记录回调将宿主取消设为真后再抛错，核对四种记录和正常返回、写入异常共八种组合。故障先停止同伴再单独核实宿主取消，未知结果在记录后复核，保留原状态和处理器次数，未发生宿主取消的故障仍按原分类。
- 记录　发现并行同伴停止后仍在执行的回调无法报告取消。引擎在各交付点判断宿主信号，工作线程单独使用协作停止信号。用结束事件作屏障复现并核实五种真实取消和一个无取消对照，四种记录状态均覆盖独立写入故障。全量回归暴露模型临时读信号被误判为终态，保留实时读取与引擎决定的界限，并补入对应变异。
- 记录　工具协作信号首次读到真实取消会记住来源，普通工具抛取消异常时也复核真实信号，避免将独立依赖或协作退出当成外部取消。保留模型读取实时信号的语义。
- 记录　评审发现的问题均先复现再修复，复验、独立复审及规范核对后通过终审。派发 worker=0，独立 reviewer=7，分别约 97、89、97、96、92、94、101 秒。
- 待办　P4-04 分离临时资料和实际交互，接入每次运行一份的动态资料及按轮组装。
- 待办　P7-04 迁移说明提醒使用七分量 RunResult record 模式的源码调整，七参构造器仍保留。


## Session 26: P4-04 分离真实交互与每轮上下文，动态资料每次运行只读一次
<!-- nonllis:session 26 -->

- **Date**: 2026-12-26 · **Task**: 12-26-p4-04-context-assembly · **Branch**: `main`
- 摘要　完成 P4-04。资料按当前身份加载一次，每轮组装可信规则、用户角色的 JSON 参考资料、历史与当前交互。显式授权的输出仍可用，工作副本、UI 通知和私密观察通道均与历史隔离。迁移 17 项。
- 提交　`94830a5aedf8ecfedce898897dacb2d27cc051db` feat(agent): 隔离每轮工作上下文和动态资料，完成 P4-04
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 370 项通过。隔离根 JDK 11、17、21 分别执行 mvn -o clean verify 628、628、998 项通过，零跳过。
- 验证　旧 Agent、Graph、State 116 项、聚焦 273 项五轮通过。虚拟线程调度并行度 1、2、8 各 4 租户 1200 请求、2400 次模型调用，记录策略零访问。1000 次跨线程授权切换、真实适配器本地兼容端点和 OPENAI_LOG=debug 额外五轮通过。
- 验证　严格 javac --release 21 -Xlint:all -Werror、jdeps、BOM 外部消费及负例、14 个示例、628 项迁移来源及汇总、21 种变异和 git diff --check 通过。
- 复核　independent review (acp_reviewer /root/p404_final（终审）、/root/p404_quota（复审）、/root/p404_boundary（复审）、/root/p404_recheck（复审）、/root/p404_review（初审）): 独立终审通过。核对 30 项文件、资料加载与准备、角色和历史边界、私密回调、并发、集成模块及 17 条迁移，验收通过。
- 记录　启用提供器时，加载会话前即禁用原始诊断与正文录制。空资料同样私密。UI 通知只走专用接收器，原始资料不写回历史，业务回答和工具的主动复述仍按真实交互对待。
- 记录　旧用例第 38 行调整为主动变更。可信指令由平台与 Agent 提供，模型的两处声明都支持多系统消息才分组，资料使用独立用户消息。先按本次工具组的边界放入 Skill，再拼接历史与前缀。
- 记录　初审和复审的反例均重新触发过。准备与发送两处，在 Skill 复核之间读取模型声明，防止两个方向的撤权漏检。私密 JVM 适配器非致命异常保留固定错误和终态。零配额优先于非致命窗口读取故障。资料模式仅允许规范化本次原始用户消息内部的内容。
- 记录　前三轮评审指出的问题均复现并修复，复验、独立复审和补充规范后全量复验与终审通过。派发 worker=0，独立 reviewer=5，分别约 160、106、101、120、107 秒。
- 待办　P4-05 每轮按实际模型、归一化消息与授权后工具估算预算，补上 P4-03 第 95 行的工具正文增长回归。


## Session 27: P4-05 对归一化模型输入、工具和预留输出执行逐轮预算
<!-- nonllis:session 27 -->

- **Date**: 2026-12-27 · **Task**: 12-26-p4-05-token-budget · **Branch**: `main`
- 摘要　完成 P4-05。按实际模型的配置及能力交集限制本轮输出，计量归一化消息、授权工具和协议开销。恰好达限正常发送，超限保留已完成步骤和操作、不重放。迁移 22 项并补齐第 95 行。
- 提交　`d5cd70022f87f578b99e0a67655ce9044251df4e` feat(agent): 按归一化请求检查逐轮 Token 预算，完成 P4-05
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 405 项通过，隔离根 JDK 11、17、21 的 mvn -o clean verify 分别 628、628、1033 项通过，零跳过。
- 验证　mvn -o -pl chain -Dtest='Agent*Test,Graph*Test,State*Test' test 116 项通过。集成上游 405 项五轮通过。虚拟线程并行度 1、2、8 各 1200 个请求、1000 次授权交错、48672 个上限组合、大文本计数和本地端点复验通过。
- 验证　javac --release 21 -Xlint:all -Werror、jdeps、15 个示例、独立 BOM 模型及预算消费应用与负例、628 个迁移来源、42 个变异与 git diff --check 通过。
- 复核　independent review (acp_reviewer /root/p405_recheck（复审），/root/p405_gate（初审）): 独立只读复审通过。35 个文件、预算与能力复核、授权和隐私、两条传输路径、Jtokkit、迁移 22 项和第 95 行、规范及验证证据验收通过。
- 记录　继承的 35 个文件与上次证据指纹一致。预算使用准备时绑定的配置快照和两处声明更小的窗口，预留按全量扣除。Jtokkit 按普通字面量计数，超长输入在 32 位计数溢出前拒绝。
- 记录　本次接续初审定位到第二次读取模型能力期间发生撤权，导致 Skill 正文仍可交付。同步、流式和预算开关 24 个组合全部复现，改为在最后一次模型读取前后复核授权。跨服务原子性仍需宿主保障。复验、独立复审通过。接续派发 worker=0，独立 reviewer=2，约 184、123 秒。
- 待办　P4-06 依次裁剪资料、精简工具结果和增量摘要，连续两次压缩后保留原始约束和完整工具组。
- 待办　P7-04 说明新增 estimates 分量及 MEASURABLE_INPUT 显式声明，保留旧构造器。


## Session 28: P4-06 按预算压缩工作上下文并保留完整交互
<!-- nonllis:session 28 -->

- **Date**: 2026-12-27 · **Task**: 12-27-p4-06-context-compaction · **Branch**: `main`
- 摘要　完成 P4-06。依次裁剪资料、精简工具结果、增量摘要早期交互。主请求与摘要分别计量，共享次数配额。原文可回放，保留工具组和最新约束，迁移 11 项窗口行为。
- 提交　`12cf07cc23d304ffd7f6f4600d45ad46f1f8d07a` feat(agent): 按输入预算压缩工作副本并保留原始交互，完成 P4-06
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 428 项通过。隔离根 JDK 11、17、21 的 mvn -o clean verify 各 628、628、1056 项通过，零跳过。
- 验证　mvn -o -pl chain -Dtest='Agent*Test,Graph*Test,State*Test' test 116 项通过，集成上游 428 项五轮通过。javac --release 21 -Xlint:all -Werror、jdeps、16 个示例、独立 BOM 与消费负例、628 项来源、162 个链接和 git diff --check 通过。
- 验证　extra406 的 4 万组历史、2200 个随机运行、1800 对并发、1728 次模型声明变化、26 个变异与 SDK debug 本地端点均通过。
- 复核　independent review (acp_reviewer /root/p406_final（终审），/root/p406_review（复审），/root/p406_gate（初审）): 独立只读终审通过。核对 34 个文件及隔离副本、压缩顺序、分组与原文回放、摘要授权时序、额度用量、图片与隐私边界、11 项迁移和规范，验收通过。
- 记录　工作副本只在主计量通过后沿用。用前缀长度记录覆盖，不按可复用调用 ID 去重。摘要按不可信资料处理，私密非流式，不递归。图片保护单独检查零估算，避免预算先拒绝遮住资料泄露。
- 记录　初审指出主模型的声明读取可能使摘要模型检查过期。已复现 24 组，改为在主复核前后比对摘要声明，最后再核对授权与取消。补充规范并全量复验和终审通过。派发 worker=0，独立 reviewer=3，约 143、153、103 秒。
- 待办　P4-07 限制工作空间与长期记忆访问，验证跨会话偏好、授权、版本、同名会话与跨租户隔离。


## Session 29: P4-07 受限工作空间和按用户隔离的长期记忆
<!-- nonllis:session 29 -->

- **Date**: 2026-12-27 · **Task**: 12-27-p4-07-workspace-memory · **Branch**: `main`
- 摘要　完成 P4-07。接入个人工作空间、跨会话长期偏好和可替换的内存存储。按租户、用户和 Agent 隔离，条件更新保留版本和来源，动态资料始终以非可信内容加载。
- 提交　`1915d4edb9ac5de28f80bbe889ba7f106edf8566` feat(agent): 隔离个人工作空间与跨会话长期记忆，完成 P4-07
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 464 项通过。根工程 JDK 11、17、21 的 mvn -o clean verify 各 628、628、1092 项通过，零跳过。
- 验证　mvn -o -pl chain -Dtest='Agent*Test,Graph*Test,State*Test' test 116 项通过，集成上游 464 项五轮通过。javac --release 21 -Xlint:all -Werror、jdeps、17 个示例、独立 BOM 消费与负例、628 个迁移来源、244 行在途映射及 git diff --check 通过。
- 验证　extra407 的 600 轮并发与授权、19200 次版本竞争、216 种会话的 10 万次随机读写、47 个变异及 SDK debug 回环 HTTP 脱敏通过。
- 复核　independent review (acp_reviewer /root/p407_versions（复审），/root/p407_storage（中断），/root/p407_scopes（读取撤权复核），/root/p407_receipts（只读视图复核），/root/p407_sealed（读取复核），/root/p407_complete（过期回执复核），/root/p407_accept（修复复核），/root/p407_final（规范复核），/root/p407_recheck（再审），/root/p407_review（复审），/root/p407_gate（初审）): 独立只读终审通过。核对 31 个文件及三个 JDK 隔离副本、归属、版本、跨会话召回、操作与冲突的 16 组权限复核、原始拒绝及真实回执、无重放与本机协议测试，验收通过。
- 记录　删除清空内容和来源，版本前进。绑定个人存储后全程私密。只允许在带副作用的处理器执行中写入，幂等标识只供核对。存储提交前复核工具授权，保留首次拒绝，策略使用不带工具权限的上下文。
- 记录　初审指出瞬时拒绝被普通工具及后置处理改写。复审期间另发现存储策略可强转取得写权限。两项均已复现并修复，独立覆盖遗忘、删除与取消及记录的动作回执。
- 记录　规范复核补验自定义适配器直接拒绝或未绑定原键。后续授权改变时在工具返回时即保留原码。写入前明确取消时内存存储正常返回、动作及运行均报告取消。
- 记录　使用自定义工具误漏副作用声明复现拒绝被当成普通业务结果，补充无写权限的独立拒绝记录。普通业务文本和真正的拒绝分开验证。
- 记录　过期上下文在操作记录回调内尝试删除时，原操作的成功回执曾被覆盖。关闭写许可同时冻结首次拒绝，取快照后再记录。记录回调复用和晚于关闭的授权检查各 1000 次通过。
- 记录　单项读取被拒时现在保留拒绝码及事件，禁止后置改写与同一处理器再写入。按名称列举仍只过滤不可见项。副作用处理器异常退出仍需核实外部状态。只读视图保留原操作的拒绝接收器，不授予工具写权限。
- 记录　读工具无后置回调时曾在存储等待中撤权后交付正文。现对原上下文和只读视图在读取前后及格式化和交付前复核发现与执行权限。
- 记录　旧版本在存储策略等待时撤权仍报告 CONFLICT。对照 16 个更新和冲突组合，每次策略允许后都要核对本次工具权限。前一评审被自动安全检查中断，完成修复和全量复验后另开独立评审。
- 记录　派发 worker=0，独立 reviewer=11，分别约 474、180、118、171、145、125、154、136、168、103、148 秒。
- 待办　P5-01 用同一执行引擎处理前台与后台委派，核对父子权限、继承、终态、用量和 Trace。


## Session 30: P5-01 统一前台与后台委派的子运行
<!-- nonllis:session 30 -->

- **Date**: 2026-12-27 · **Task**: 12-27-p5-01-child-runs · **Branch**: `main`
- 摘要　完成 P5-01，前台与后台委派共用运行引擎，按目标隔离权限、历史、用量和 Trace，父级退出时收束未完成的子任务。
- 提交　`5719c03825cecd27adf9ca20a314ece59569efc2` feat(agent): 统一前台与后台委派的子运行，完成 P5-01
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 500 项通过，根工程 JDK 11、17、21 的 mvn -o clean verify 分别 628、628、1128 项通过，均零跳过。
- 验证　mvn -o -pl chain -Dtest='Agent*Test,Graph*Test,State*Test' test 116 项通过，集成及上游 500 项连续五轮通过。javac --release 21 -Xlint:all -Werror、jdeps、18 个示例、独立 BOM 消费和负例、628 项来源、38 项迁移、184 个链接及 git diff --check 均通过。
- 验证　stress501 和 mixed501 通过。三种调度并行度各 100 轮、回环 SDK 双传输发送前停止与脱敏 12 轮、44 处变异、同 ID 同 UUID 100 轮、混合并发 800 父及 4800 子全部通过。
- 复核　independent review (acp_reviewer /root/p501_spec（终审），/root/p501_migration（迁移复审），/root/p501_receipts（回执复审），/root/p501_recheck（复审），/root/p501_accept（初审）): 独立只读终审通过。复核 51 个文件及五份验证副本，覆盖父子隔离与授权、历史与 Skill、排队退出、交付、用量、Trace、38 项迁移与规范，验收通过。
- 记录　前后台共用子 Run，默认不传历史。选择历史时持续复核先前交付的前台记录。复现并修复撤权后转交、父级 Skill 复核串用子 Trace 以及排队取消缺少终态和子根。
- 记录　回执保护由匹配 UUID 文本改为核对步骤、位置和消息对象，避免误拦普通工具结果压缩。修订显式共享模型、构建时命名冲突、历史默认关闭的分类，补充父终态正文与默认历史断言，复验通过。
- 记录　本次接续派发 worker=0，独立 reviewer=5，合计约 8 分钟。初审与前两轮复审指出的问题已修复，迁移复审和规范终审通过。
- 待办　P5-02 完善每个父运行的后台排队、并发上限、转向、等待超时与取消，显式和隐式交付共用一次消费，核对 13 项迁移。


## Session 31: P5-02 后台子任务排队、控制与单次交付
<!-- nonllis:session 31 -->

- **Date**: 2026-12-27 · **Task**: 12-27-p5-02-background-children · **Branch**: `main`
- 摘要　完成 P5-02，按父运行调度后台子任务，支持查询、转向、限时收集与单次交付，退出前收束全部工作。
- 提交　`ab0696ee506bb9c3d44c3c48d7af8b11818ef439` feat(agent): 支持后台子任务排队、控制与单次交付，完成 P5-02
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 524 项通过，根工程 JDK 11、17、21 的 mvn -o clean verify 各 628、628、1152 项通过，均零跳过。
- 验证　mvn -o -pl chain -Dtest='Agent*Test,Graph*Test,State*Test' test 116 项通过，集成及上游 524 项连续五轮通过。javac --release 21 -Xlint:all -Werror、jdeps、19 个示例、独立 BOM 消费与负例、13 项迁移、191 个链接及 git diff --check 均通过。
- 验证　stress502 三种调度并行度各 50 轮，SDK 两种传输 12 轮，mixed501 与 mixed502 共 1600 父和 9600 子、deadline502 共用截止时间及 candidates502 九次授权停止检查均通过。
- 复核　independent review (acp_reviewer /root/p502_spec（终审），/root/p502_recheck（修复复审），/root/p502_gate（初审）): 独立只读终审通过。26 个文件与五份构建副本均已核对，覆盖后台队列和并发、超时及停止信号、转向、单次消费、控制与历史授权、Skill、13 项迁移和项目规范，验收通过。
- 记录　每个父运行默认允许一个后台任务，超时时间默认 60 秒。一次显式等待超时保留领取权，父级收集共用截止时间，已交付的显式回执按获取步骤复核两次授权。
- 记录　初审发现子任务复核父授权时看不到本次停止信号。单任务复现后修复原委派、历史回执与 Skill 的信号传递，保留父级身份，复验零发送。补齐前台并行回填、进度、注解工具及子模型超限的失败配对。
- 记录　本次派发 worker=0，独立 reviewer=3，合计约 5 分钟。初审指出的阻塞问题已修复，复审和补充规范后的终审均通过。
- 待办　P5-03 系统验证子任务排队、启动、控制与结果交付各时点的撤权组合。


## Session 32: P5-03 子任务启动、控制与交付时的动态授权复核
<!-- nonllis:session 32 -->

- **Date**: 2026-12-27 · **Task**: 12-27-p5-03-delegation-authorization · **Branch**: `main`
- 摘要　完成 P5-03，补齐子任务启动、控制与交付时的授权复核，保留其他获准请求的领取机会，并按原位置报告隐式拒绝。
- 提交　`ed38e59ff6b0c9c5192b56a2604beecc2013286b` fix(agent): 复核子任务启动、控制与交付授权，完成 P5-03
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 541 项通过，根工程 JDK 11、17、21 执行 mvn -o clean verify 分别通过 628、628、1169 项，均零跳过。
- 验证　mvn -o -pl chain -Dtest='Agent*Test,Graph*Test,State*Test' test 116 项通过，四组 Agent 专项 36、32、31、31 项通过，集成和上游模块连跑五轮各 541 项通过。javac --release 21 -Xlint:all -Werror、jdeps、独立 BOM 消费和负例、19 个示例、21 项迁移逐条对照、193 个文档链接和 git diff --check 均通过。
- 验证　stress503 在调度并行度 1、2、8 各 50 轮通过，SDK 两种传输 12 轮通过，mixed501 与 mixed502 共 1600 父运行和 9600 子任务、deadline502 共享截止时间、candidates502 九组停止信号均通过。
- 验证　RunMethod 额外运行 DelegatedModelCancellationTest 双传输 200 轮、ChildCancellationTest#aBlockedHostSignal 确定性回归 500 轮全部通过。
- 复核　independent review (acp_reviewer /root/p503_final（终审）、/root/p503_spec（规范评审）、/root/p503_recheck（修复复审）、/root/p503_gate（初审）): 独立只读终审通过。核对 17 个文件与五份构建副本，覆盖发现、目标和记录归属、登记及排队、动态双向撤权、单次领取、停止信号、隐式拒绝、历史和会话、诊断净化、21 项迁移、项目规范及复验报告，验收通过。
- 记录　只拒绝单次获取且尚未领取时保留结果。进入后置处理后撤权丢弃正文，隐式拒绝按原步骤和位置报告一次。显式回执在历史、发送和提交时同时复核原委派与获取权限，外部受理一致性由宿主保证。
- 记录　初审指出原委派复核期间只撤销控制权限的时序问题及第 450 行普通工具目录的证据缺口。用三个失败用例复现转向写入、提前领取和会话提交，调整双份授权复核顺序，补齐普通工具与委派共存断言后完整复验通过。
- 记录　补齐第 448 行模型端的多目标顺序检查后，重复集成第五轮出现父级退出后多发一次请求。用屏障分开整批停止与单条取消复现后，在宿主信号查询返回时重读整批停止标记。修复后全量复验及额外压力验证通过。
- 记录　本次派发 worker=0，独立 reviewer=4，合计约 6 分钟。初审问题均已修复并通过复审，补充规范后通过评审，新增停止信号修复及回归后再做全量验证和独立终审，全部通过。
- 待办　P5-04 支持敏感操作等待审批、批准、拒绝和恢复，验证重复批准只执行一次，批准后仍检查当前权限。


## Session 33: P5-04 敏感工具的人工审批与运行恢复
<!-- nonllis:session 33 -->

- **Date**: 2026-12-27 · **Task**: 12-27-p5-04-tool-approval · **Branch**: `main`
- 摘要　完成 P5-04，让宿主为敏感工具逐项审批。原运行收到决定后复核权限和实际绑定值，只有匹配且获准的操作能执行一次。
- 提交　`f3a7c60685baba272ae8e379b7638cd38c50a529` feat(agent): 支持敏感工具单次审批、恢复与授权复核，完成 P5-04
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 572 项通过，根工程 JDK 11、17、21 的 mvn -o clean verify 分别通过 628、628、1200 项，均零跳过。
- 验证　mvn -o -pl chain -Dtest='Agent*Test,Graph*Test,State*Test' test 116 项通过，七组专项 18、51、57、43、85、74、26 项通过，集成与上游连跑五轮各 572 项通过，六个审批测试类共 30 项通过。
- 验证　javac --release 21 -Xlint:all -Werror、jdeps、BOM 独立消费及负例、20 个 Agent 示例、628 个迁移来源、206 个文档链接、31 个锚点、29 项文件指纹和 git diff --check 均通过。
- 验证　stress504 调度并行度 1、2、8 各 50 轮、两种传输 12 轮通过。ApprovalStorm 三轮各 1200 项并发审批，均有 300 次发信和 1200 个唯一终态。RunMethod 九组回归各 500 轮、子运行局部撤权 200 轮、mixed501 和 mixed502、DeadlineProbe、SignalProbe 均通过。
- 复核　independent review (acp_reviewer /root/p504_final（终审）、/root/p504_wait（复审）、/root/p504_recovery、/root/p504_delivery、/root/p504_channels、/root/p504_recheck、/root/p504_gate): 独立只读终审通过。核对完整 29 项变更与五份构建副本，覆盖同步及流式场景、请求归属、批准后复核、外部记录、绑定值、委派及撤权、并发退出、渠道异常、隐私、压力与独立消费证据和项目规范，验收通过。
- 记录　审批绑定每请求专属的决定。等待保留原运行和并发名额，父子共享待决数。人工拒绝和通道故障只作用于该项，失去必要的委派权限时传播给本次运行和后代。实际外部授权、审批人身份和工单清理由宿主保证。
- 记录　用屏障复现草稿核对和绑定访问器期间撤权仍会发信、草稿权限失效后同伴没有退出、实际浮点负零丢失。调整复核顺序，按序比较同一绑定的实际值并保留浮点符号，登记后拦截写 NOT_STARTED，完整复验通过。
- 记录　独立复审发现渠道异常误取消运行、错误类型和调度被拒时无法退出、异常文本方法抛错、单参数 anyOf 派生宿主 Future。逐次用反例验证后在 handle 收敛结果，仅查询从属阶段的状态和成功值，框架线程自行限时休眠。真实中断和迟到回复另行验证，完整复验通过。
- 记录　本次派发 worker=0，独立 reviewer=7，合计约 23 分钟。五次评审意见均已复现并逐轮修复、复验，第六次独立复审和补齐规范后的第七次独立终审通过。
- 待办　P6-01 迁移类型安全工作流，覆盖条件路由、独立快照、失败事件、Trace 和准确计步。


## Session 34: P6-01 类型安全工作流
<!-- nonllis:session 34 -->

- **Date**: 2026-12-27 · **Task**: 12-27-p6-01-typed-workflow · **Branch**: `main`
- 摘要　完成 P6-01，以类型化工作流运行评审分流，隔离历史、事件和可选 Trace，并在结果中准确报告失败节点与运行 ID。
- 提交　`70e56a7c214fc0837ba4f24311ae56ef8a1bfae1` feat(workflow): 实现类型安全工作流、独立快照和失败定位，完成 P6-01
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 610 项通过，根工程 JDK 11、17、21 的 mvn -o clean verify 分别通过 628、628、1238 项，均零跳过。
- 验证　mvn -o -f nonchain-parent/pom.xml -pl :nonchain-workflow -am clean verify 40 项通过，执行与路由、异常处理及步数、订阅与快照、Trace 四组专项各 6、18、17、23 项通过，模块和上游五轮各 40 项通过，旧版 Agent、Graph、State 专项 116 项通过。
- 验证　javac --release 21 -Xlint:all -Werror、jdeps、BOM 独立消费及负例、3 个工作流与 20 个 Agent 示例、628 项旧来源和 24 项跨构建对应、文档链接与 git diff --check 均通过。
- 验证　RunMethod 以调度并行度 1、2、8 各执行 6 套工作流测试 50 轮通过。java -ea WorkflowProbe 验证 4000 条参考路径及恰好 10 万步结束的循环通过。
- 复核　independent review (acp_reviewer /root/p601_final（终审）、/root/p601_recheck（复审）、/root/p601_gate（初审）): 独立只读终审通过。核对24项变更与五份构建副本，覆盖场景09、定义冻结、步数、异常、事件、快照、Trace、嵌套及并发、CSV 24项和项目规范，验收通过。
- 记录　调用者提供不可变状态或业务快照策略，按订阅者、历史和授权的 Trace 分别取样，历史失败保留已完成工作并清理录制状态。节点成功后先记入执行表和历史再进行路由，下一步前检查上限。异常正文只交给可信诊断。
- 记录　新增用例复现业务异常直接抛出、快照失败中断事件及历史取样出错后仍保留早期 Trace 状态。分类并隔离后逐项复验通过。独立初审指出三个旧版异常断言的分类差异。将 CSV 第 183、184、194 行改为主动变更，同步统计和证据，补验路由及 Error 原异常与运行 ID 的关联，完整复验通过。
- 记录　本次派发 worker=0，独立 reviewer=3，合计约 6 分钟。初审问题修正并通过独立复审，补入规范和复审建议的双运行屏障后全量复验并通过独立终审。
- 待办　P6-02 迁移文档解析、OCR、清洗和切分，用原样例验证正文顺序、来源和片段位置。


## Session 35: P6-02 文档解析、OCR、清洗与切分
<!-- nonllis:session 35 -->

- **Date**: 2026-12-28 · **Task**: 12-27-p6-02-document-processing · **Branch**: `main`
- 摘要　完成文档解析、可插拔本机 OCR、清洗、来源定位与应用侧模型切分，核对 104 项迁移用例。
- 提交　`f2a339942044de8bca039720223bebd12650f507` feat(document): 迁移文档解析、OCR、清洗与可追溯切分，完成 P6-02
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 通过 760 项，根 mvn -o clean verify 在 JDK 11、17、21 分别通过 628、628、1388 项，旧版专项 116 项通过。
- 验证　mvn -o -f nonchain-parent/pom.xml -pl :nonchain-document -am clean verify 文档 127 项及 Javadoc 通过，:integration-tests -am clean test 通过 722 项，文档与切分 5 轮各 150 项通过。
- 验证　javac --release 21 -Xlint:all -Werror、jdeps、BOM 独立消费、java --limit-modules=java.base、7 份原件字节、104 组方法映射、本机双 OCR、16 页识别、8 万组计量及拼接、230 个链接与 git diff --check 均通过。
- 复核　independent review (acp_reviewer /root/p602_gate /root/p602_recheck /root/p602_confirm /root/p602_xmlreview /root/p602_final): 独立评审与终审通过。已核对 90 个文件、最终规范和验收证据、104 项迁移、原件顺序及定位、OCR 进程、组合预算和 Word 兼容分支。
- 记录　基础模块只依赖 core 和按需引入的格式库。生成正文只标可信来源段。跨元素的片段标记首末元素范围，模型切分放在应用侧。
- 记录　在独立评审后复现并修正组合定位、空白分隔、超长原子项预算和 Word 表格及嵌套内容控件，补清洗后空元素、兼容分支选择等回归。完成复验与最终独立复审。
- 记录　dispatch: worker=0 reviewer=5 (~16m)，主会话负责实现、验证、集成与归档。
- 待办　P6-03 版本化文档入库与批量向量化。


## Session 36: P6-03 版本化文档入库与批量向量化
<!-- nonllis:session 36 -->

- **Date**: 2026-12-28 · **Task**: 12-28-p6-03-knowledge-index · **Branch**: `main`
- 摘要　按授权范围完成版本化文档入库、批量向量化、幂等重试和来源回查。
- 提交　`d76a7f38ce10cd9fe04469fa276516ec01f292b3` feat(rag): 支持版本化入库、幂等重试与批量向量化，完成 P6-03
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 通过 783 项，根 mvn -o clean verify 在 JDK 11、17、21 分别通过 628、628、1411 项，旧版专项 116 项通过。
- 验证　mvn -o -f nonchain-parent/pom.xml -pl :nonchain-rag -am clean verify 和 Javadoc 通过，模块 21 项。:integration-tests -am clean test 通过 745 项，5 轮各 23 项和 5 类累计 150 轮均通过。
- 验证　java -Djdk.virtualThreadScheduler.parallelism=1、2、8 各 100 版 × 24 个虚拟线程竞争通过。javac --release 21 -Xlint:all -Werror、jdeps、BOM 仓库外消费、628 行迁移来源、235 个链接及 git diff --check 通过。
- 复核　independent review (acp_reviewer /root/p603_gate /root/p603_final /root/p603_proof): 独立评审与终审通过。覆盖最终 26 个文件、范围绑定、批次检查、并发赢家和故障重试、来源定位、规范和验证证据。
- 记录　采用结构化的来源键。范围绑定到存储视图，先验证所有批次再原子发布整版。已提交版本对比原始字段和正文，避免并发向量波动造成误判。
- 记录　根据独立评审区分平台线程重复与真实虚拟线程，增加独立并发验证并明确可选字符串值的边界。复审后再明确存储错键与同键冲突的异常边界，补精确断言后全量复验并独立复审。
- 记录　dispatch: worker=0 reviewer=3 (~5m)，主会话负责实现、验证、集成与归档。
- 待办　P6-04 召回、融合、重排序与最终截断。


## Session 37: P6-04 召回、融合、重排和最终截断
<!-- nonllis:session 37 -->

- **Date**: 2026-12-28 · **Task**: 12-28-p6-04-retrieval · **Branch**: `main`
- 摘要　完成授权范围内的双路召回、融合、重排、最终截断与相邻扩展，逐项核对 76 条迁移。
- 提交　`f2cde8613f3dbc0b9cd6f87ab9e14077fdcf2ddd` feat(rag): 拆分召回、客户端融合、重排和最终截断，完成 P6-04
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 通过 854 项，根 mvn -o clean verify 在 JDK 11、17、21 分别通过 628、628、1482 项，旧版专项 116 项通过。
- 验证　mvn -o -f nonchain-parent/pom.xml -pl :nonchain-rag -am clean verify 和 Javadoc 通过，模块 89 项。:integration-tests -am clean test 通过 816 项，5 轮各 94 项和 8 类各 300 轮、HTTP 10 轮通过。
- 验证　javac --release 21 -Xlint:all -Werror、jdeps、BOM 仓库外消费、76 行对照两份报告、10000 组融合复算、遥测与冲突复验、文档链接及 git diff --check 通过。
- 复核　independent review (acp_reviewer /root/p604_gate /root/p604_recheck /root/p604_final): 独立评审和终审通过。核对最终 37 个文件、双路限制与授权、评分、相邻扩展、遥测隔离、迁移证据、规范和示例。
- 记录　每路先在限定范围召回，检查两路完整来源再截窗，客户端融合后给出候选，模型按下标重排，最后截断。初排第四名进入前三，50 条评分后取 5 条。
- 记录　复现并修复了截窗丢失矛盾来源及非致命遥测异常。补真实 HTTP 重复文本、前后标志、枚举顺序及小数权重全链路。按旧断言更正 7 条迁移分类并更新总数。全量复验及最终复审通过。
- 记录　dispatch: worker=0 reviewer=3 (~7m)，主会话负责调研、实现、验证与收尾。
- 待办　P6-05 Elasticsearch 写入、召回和过滤。


## Session 38: P6-05 Elasticsearch 入库、检索与范围过滤
<!-- nonllis:session 38 -->

- **Date**: 2026-12-28 · **Task**: 12-28-p6-05-elasticsearch · **Branch**: `main`
- 摘要　完成授权范围内的 Elasticsearch 版本化入库、查询过滤、向量与 BM25 检索和客户端融合，逐项核验 57 条迁移。
- 提交　`f53c7ed07ba1abf1fb3d45ab97646a11231eef2d` feat(elasticsearch): 支持版本化入库、范围过滤和混合检索，完成 P6-05
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 通过 906 项。根 mvn -o clean verify 在 JDK 11、17、21 分别通过 628、628、1534 项，专项 66 项各 5 轮和旧版 116 项均通过。
- 验证　mvn -o -f nonchain-parent/pom.xml -pl :nonchain-elasticsearch -am clean verify 与 Javadoc 通过，RAG 121 项、ES 离线 20 项。bash integrations/nonchain-elasticsearch/test-elasticsearch.sh -o 与独立节点实测各 6 项通过。真实 ES 9.5.5 的 146 个条件与 69 段排序和来源对照通过。
- 验证　javac --release 21 -Xlint:all -Werror、jdeps、外部 BOM 两份示例及实测读写、57 行双份测试报告、300 轮查询、5 类网络检查各 10 轮、字符边界、文档链接和 git diff --check 通过。
- 复核　independent review (acp_reviewer /root/p605_gate /root/p605_recheck /root/p605_final): 修复后独立复审与终审通过。已核对最终 38 个文件、版本与并发、作用域和字段过滤、错误处理、真实服务、迁移、依赖和规范。
- 记录　使用固定授权范围、单条文档版本条件写、两层嵌套字段、精确余弦与 BM25，检查两路完整来源后再截窗。原始向量与归一化评分向量分别保存。
- 记录　复现并修复窗外冲突、极值向量、完整响应超时、错误分类、过滤前维度检查与正文读写上限。宿主授权覆盖后续重构各项决策和本地提交。
- 记录　dispatch: worker=0 reviewer=3 (~8m)，主会话调研、实现、复验和提交。
- 待办　P6-06 带可回查来源与无命中状态的 RAG 问答。


## Session 39: P6-06 带可回查引用的 RAG 问答
<!-- nonllis:session 39 -->

- **Date**: 2026-12-28 · **Task**: 12-28-p6-06-cited-answers · **Branch**: `main`
- 摘要　串联 UTF-8 文档、版本化入库、检索与私密回答，返回可回查的来源，空命中时不调用回答模型。
- 提交　`73beb5df6f8370b595f3fc94ac6d92ce06e30cf8` feat(rag): 支持带来源的私密问答与显式无命中，完成 P6-06
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 通过 930 项。根 mvn -o clean verify 在 JDK 11、17、21 分别通过 628、628、1558 项。专项 24 项各 5 轮和旧版 116 项通过。
- 验证　mvn -o -f nonchain-parent/pom.xml -pl :nonchain-rag -am clean verify 与 Javadoc 通过，RAG 142 项。:integration-tests -am clean verify 通过 872 项。4 类问答测试各 300 轮、回环 HTTP 各 10 轮、真实 ES 9.5.5 组合 3 轮通过。
- 验证　javac --release 21 -Xlint:all -Werror、jdeps、外部 BOM 示例、错误原因与实时上限复验、628 来源核对、255 个文档链接、37 个锚点和 git diff --check 通过。
- 复核　independent review (acp_reviewer /root/p606_gate /root/p606_recheck /root/p606_final): 独立复审和终审通过，核对最终 18 个文件、私密调用、引用与排序、无命中、配置复核、错误分类、并发隔离、示例及规范。
- 记录　来源按实际发送给模型的最终片段绑定。模型生成的文档标识不能改写引用。授权的空结果显式返回 NO_MATCH。自动混合检索和指定条件的纯文本或混合检索共用回答协议。
- 记录　复现并修复了空重排后的范围复核、空白与截断原因区分、配置默认值超出实时上限的问题，补充准备期更换模型标识保护并复验。
- 记录　dispatch: worker=0 reviewer=3 (~6m)，主会话完成调研、实现、验证与收尾。
- 待办　P6-07 合并 JDBC 逻辑，在真实 MySQL 与 PostgreSQL 上验证存储。


## Session 40: P6-07 共享 JDBC 会话和 Trace 存储
<!-- nonllis:session 40 -->

- **Date**: 2026-12-28 · **Task**: 12-28-p6-07-jdbc · **Branch**: `main`
- 摘要　提供共享的 JDBC 会话与 Trace 存储，在 MySQL、PostgreSQL 上验证完整归属、版本追加、清空、并发及回执故障。
- 提交　`fe6b8aea482c0e4fe9a50598f9239c8664bb9be3` feat(jdbc): 统一 MySQL 和 PostgreSQL 的版本化会话与运行记录，完成 P6-07
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 通过 965 项。根 mvn -o clean verify 在 JDK 11、17、21 分别通过 628、628、1593 项。专项 35 项各 5 轮和旧版 116 项通过。
- 验证　mvn -o -f nonchain-parent/pom.xml -pl :nonchain-jdbc -am clean verify 与 Javadoc 通过 558 项。bash integrations/nonchain-jdbc/test-jdbc.sh -o 和另一组 MySQL 8.0.46、PostgreSQL 17.11 分别通过每库 33 项，真实并发和故障各 12 轮、离线适配和并发 250 轮通过。
- 验证　javac --release 21 -Xlint:all -Werror、jdeps、仓库外 BOM 消费与两库实际读写、双故障原对象与远程 Docker 拒绝探针、628 条来源和 34 条数据库迁移映射、文档与 git diff --check 通过。
- 复核　independent review (acp_reviewer /root/p607_gate /root/p607_recheck /root/p607_regression /root/p607_resource_review /root/p607_final): 独立复审和终审通过，覆盖两个编码适配、事务和资源释放、隔离和并发、双故障诊断、真实数据库、依赖方向、迁移映射及项目规范。
- 记录　复用 Agent 的版本化编码，归属键同时保存四字段精确表示。追加和清空共用事务锁，只有明确版本不符才报告冲突。Trace 按归属和运行 ID 原子替换，驱动由宿主提供。
- 记录　复现并修复回滚后未恢复连接、非致命驱动错误原文透出、Docker 端点未限定本机及关闭时致命错误丢失。禁用附加异常或复用同一错误时也直接确定关闭优先级。补充连接池释放顺序，完成复验与独立复审。
- 记录　dispatch: worker=0 reviewer=5 (~11m)，主会话完成调研、实现、验证和收尾。
- 待办　P7-01 落地十个独立可运行的应用场景与工作流和 Agent 的关联追踪。


## Session 41: P7-01 十个可运行的 Java 21 应用
<!-- nonllis:session 41 -->

- **Date**: 2026-12-28 · **Task**: 12-28-p7-01-runnable-examples · **Branch**: `main`
- 摘要　把 P0 的十个场景落到 Java 21 应用，在真实框架上核对正常、失败路径和按最小依赖独立运行的能力。
- 提交　`bcea64667bad36249aab5fbd48df214ec1269acf` feat(examples): 提供十个独立运行的 Java 21 示例与跨模块追踪，完成 P7-01
- 验证　mvn -o -f nonchain-parent/pom.xml clean verify 通过 990 项。根 clean verify 在 JDK 11、17、21 分别通过 628、628、1618 项。integration-tests -am clean verify 通过 916 项，追踪 4 项各 5 轮与旧版 116 项通过。
- 验证　十个 run.sh 入口和十个仓库外 java 调用通过，非法编号拒绝。独立 BOM 消费验证 21 项，五种 runtime 依赖树和 Testkit 反例通过。Agent 和追踪测试在 1、2、8 三种调度并行度下各通过 12、20 轮。
- 验证　javac --release 21 -Xlint:all -Werror、jdeps、bash -n、文档链接、628 条历史来源、3 项同名应用层迁移与 git diff --check 通过。
- 复核　independent review (acp_reviewer /root/p701_review /root/p701_recheck /root/p701_final /root/p701_counts): 独立评审与终审通过，覆盖十个应用、最小依赖、并发及错误处理、组合追踪、迁移映射和项目规范。
- 记录　将十个入口分到五种直接依赖中，应用独立消费 BOM。只使用本机回环 HTTP、可计数的宿主模型和合成业务数据。测试覆盖实际框架的授权、压缩、状态和副作用。
- 记录　应用按工作流运行 ID、节点步号、父工具位置和作用域内的运行 ID 关联父子 Trace，导出仅包含树结构。维持工作流和 Agent 的生产依赖边界。复现错挂同组首个工具时仅按类型断言遗漏，新增按委派工具跨度 ID 比对，复验错误副本被拦截。再验证多余节点的反例并补全单根、单节点和跨度总数断言。
- 记录　dispatch: worker=0 reviewer=4 (~11m)，由主会话调研、实现、验证与收尾。
- 待办　P7-02 在多用户共享运行时中验证个人数据、工具权限、子代理、用量和真实存储。


## Session 42: P7-02 多用户 Personal Agent 端到端验收
<!-- nonllis:session 42 -->

- **Date**: 2026-12-28 · **Task**: 12-28-p7-02-personal-acceptance · **Branch**: `main`
- 摘要　在同名会话、并行工具和子任务上完成多用户 Agent 的五类验收，并在重新打开的数据库中核实归属与写入版本。
- 提交　`e09a3c3da6583147e07794f88b08fcbe0d061ee2` test(examples): 验证多用户 Agent 隔离、持久化与授权，完成 P7-02
- 验证　1.0 父工程 clean verify 通过 1000 项，根 JDK 11、17、21 各通过 628、628、1628 项。独立 integration-tests -am clean verify 通过 959 项，旧版专项 116 项，三个旧方法和当前迁移清单核对通过。
- 验证　十项综合测试在 H2 重复五轮，并在虚拟线程调度并行度 1、2、8 下各通过十二轮。临时 MySQL 8 和 PostgreSQL 17 各通过 33 项契约、10 项验收，另各复跑验收四轮，确认容器已清理。
- 验证　五个独立错误副本均触发对应断言。Java 21 严格编译、jdeps、JDBC 和模型 BOM 仓库外消费、负例、脚本、本机 Docker 限制、文档及 git diff --check 全部通过。
- 复核　independent review (acp_reviewer /root/p702_review /root/p702_final): 独立评审和规范终审通过，覆盖五项场景、数据库归属、同步和流式、授权、版本冲突、回归证据及历史方法。
- 记录　在同一实例并发测试资源、身份、历史、进度和按工具位置关联的 Trace。旧匿名调用改为第三个已认证身份，交换继承资料的子任务排队顺序。
- 记录　用测试宿主和预先分配的单个偏好键验证误绑定、跨会话召回、版本、来源和冲突。分别验证压缩失败、子模型启动前和交付时撤权、同参数旧批准回放及回答后竞争写入。未改动生产依赖或外部数据。
- 记录　dispatch: worker=0 reviewer=2 (~5m)，由主会话调研、实现、验证与收尾。
- 待办　P7-03 切换 Java 21 根构建，按历史基线清理旧模块并验证公开类型和依赖。


## Session 43: P7-03 统一 Java 21 根构建和检查模块边界
<!-- nonllis:session 43 -->

- **Date**: 2026-12-28 · **Task**: 12-28-p7-03-java21-boundaries · **Branch**: `main`
- 摘要　统一 Java 21 根构建与覆盖率，按 Git 基线移除六个旧模块并检查 22 份 POM、11 个库的依赖和公开类型。
- 提交　`0b63c4d032fd21806ce4e6d8b514cf22f8870095` refactor(build): 统一 Java 21 构建并清理旧模块，完成 P7-03
- 验证　mvn -o -B -ntp clean verify、独立 -f nonchain-parent/pom.xml 和 -Pcoverage 三套各通过 1000 项，17 个测试模块零跳过，11 个库合计行覆盖率 95.97%。JDK 11、17 在入口按预期拒绝。
- 验证　基线 22c377b 在 11、17、21 各通过 628 项，按名称核验原始方法。295 个被移除文件和 621 个本地忽略文件均逐项核对。当前 617 条迁移记录的 100 个目标套件通过 664 项。
- 验证　python3 scripts/verify-modules.py、scripts/test_verify_modules.py 五项回归、24 项拒绝反例、17 组严格编译、仅安装 13 个坐标、BOM 独立消费和反例、三份 YAML、链接检查与 git diff --check 均通过。
- 复核　independent review (acp_reviewer /root/p703_review /root/p703_recheck /root/p703_final): 修正后独立复审与终审通过，覆盖根构建、继承关系、旧文件基线、公开签名、应用聚合、安装范围、规范和回归证据。
- 记录　首轮评审未通过，主会话复现父工程的版本管理漏检、示例聚合缺失和安装配置覆盖，增加继承与五组应用检查、独立反例及 CI 回归。修正后全量复验、独立复审与规范终审通过。
- 记录　保留旧 Git 基线和标签，不删除原本忽略的文件。CI 只在本地核对配置和构建，未提交远程作业。
- 记录　dispatch: worker=0 reviewer=3 (~5.4m)，由主会话调研、实现、验证与收尾。
- 待办　P7-04 更新安装和迁移文档，补旧消息缺失可见性标记的最后一项迁移验收。


## Session 44: P7-04 统一 1.0 文档并演示旧数据核验
<!-- nonllis:session 44 -->

- **Date**: 2026-12-28 · **Task**: 12-28-p7-04-docs-migration · **Branch**: `main`
- 摘要　统一 1.0 入门、安装、模块、示例和升级指南，用合成数据核验旧消息归属和可见性，补齐第 383 行迁移。
- 提交　`9ef94e9a483d0206b85218ead96ccc902366ba1e` docs: 统一 1.0 指南并验证旧消息迁移，完成 P7-04
- 验证　JDK 21 根、独立父工程及覆盖率构建各通过 1010 项，零失败、零跳过，11 库 JaCoCo 行覆盖率 95.98%。模块检查、五项 Maven 继承回归、17 组严格编译与 JDK 11/17 反例全部通过。
- 验证　LegacyDataMigrationTest 和 AgentOutputChannelsTest 共十项通过，调度并行度 1、2、8 各复跑二十轮，十一份故障副本均触发预期断言。三套历史 628 项来源与当前 618 条迁移、101 个目标套件均已核对。
- 验证　从 Markdown 提取入门 POM 和 Java 类做仓库外消费，11 个完整示例编译运行、四个片段严格编译。十个入口、五组消费应用测试与依赖反例、34 页可达性、链接和 git diff --check 通过。
- 复核　independent review (acp_reviewer /root/p704_review /root/p704_recheck /root/p704_types /root/p704_final /root/p704_spec): 独立评审和规范终审通过，核对旧消息导入、输出通道、迁移清单、文档与示例、独立 Maven 消费和回归证据。
- 记录　旧消息演示仅接受与外部核验依据完全一致的批次、来源、目标和顺序。使用版本零一次性追加完整交互，回执异常需对账。没有操作已有存储或模型。
- 记录　保留全部原有文档页面路径，更新到 Java 21。修正 run/start 与流式输出的关系，八种组合逐一检查。首轮核实并修正 Trace、受信诊断与模型默认校验说明。第二轮通过失败断言复现溢出数值被当成文本，改为先检查原类型，补测后 78 个无效批次保持零写入。修订规范和事件表述后，在独立副本重验并由新线程终审通过。
- 记录　dispatch: worker=0 reviewer=5 (~14m)，由主会话调研、实现、验证与收尾。
- 待办　P7-05 构建 1.0.0 正式制品，完成独立消费、真实存储、文档和本地发行验证。


## Session 45: P7-05 验证发布制品并完成 1.0.0 本地发布
<!-- nonllis:session 45 -->

- **Date**: 2026-12-28 · **Task**: 12-28-p7-05-local-release · **Branch**: `main`
- 摘要　完成 Nonchain 1.0.0 本地发行配置、可复验制品、真实存储和独立应用验收，重构路线图 41 项全部通过。
- 提交　`6dacd0a54cc0f0771e443401006186f60fef6792` build: 生成可复验的 1.0.0 本地发行包，完成 P7-05
- 验证　JDK 21 下的 mvn -o clean verify、独立父工程、coverage、隔离安装、coverage,release 和两份 -Prelease clean install 各通过 1,010 项，方法与次数一致，零失败、零跳过。两次 JaCoCo 行覆盖率均为 7,376 / 7,686，即 95.97%。JDK 11、17 均按预期拒绝。
- 验证　python3 scripts/verify-modules.py 核对 11 库和 388 个类，17 个模块通过严格编译。test_verify_modules.py、test_local_docker.py、test_package_release.py 分别通过 10、6、6 项。核对 22 个有效 POM 以及 13 项可安装坐标。
- 验证　python3 scripts/package-release.py 打包和内外两层 SHA-256 校验通过，含 33 个 JAR 和 13 份 POM，两个隔离安装、组合构建和文档重建均产生相同 ZIP。独立应用从解包目录加载全部 11 个库，缺件、损坏、冲突和并发重试测试均通过。
- 验证　bash integrations/nonchain-jdbc/test-jdbc.sh -o 在 MySQL 8.0 和 PostgreSQL 17 各通过 43 项并另复跑四轮多用户验收。bash integrations/nonchain-elasticsearch/test-elasticsearch.sh -o 通过 6 项。临时容器全部回收，原有容器集合保持不变。
- 验证　bash examples/quickstarts/run.sh 01 至 10 离线运行通过。五组外部示例 21 项及依赖反例、628 项历史测试去向、11 个迁移反例、35 页文档、690 个链接、136 个锚点、41 项路线图和 git diff --check 均已核对。
- 复核　independent review (acp_reviewer /root/p705_review /root/p705_final): 独立首评与全量终审通过。核对 48 个文件的最终清单、CI 与发行说明、Maven 附件和独立消费、Docker 隔离清理、全量测试、迁移记录及规范，首评文档问题已修正。
- 记录　将 1.0.0 的分发范围限定在本地，默认跳过部署，保留项目原有许可、开发者和 SCM 元数据。固定归档时间，同名不同内容拒绝覆盖。第三方缓存排除整个项目命名空间，防止漏装父 POM 或库被旧缓存掩盖。
- 记录　统一 Docker 本机套接字、随机回环端口和按本次容器 ID 清理的行为。首评发现模块指南未跟进 CI 组合构建，已对照 YAML 复现并修正，补充发行和存储验证规范后，按最终 48 文件清单重新全量复验。
- 记录　dispatch: worker=0 reviewer=2 (~5m)，由主会话调研、实现、验证与收尾。
- 待办　从归档 Git 树在独立目录重建制品，与已验收的 ZIP、摘要和运行结果比对一致后放入本机 build/releases 并标记本地 v1.0.0。不对外发布。


## Session 46: 修复 2026-12-28 每日审计确认的 17 项问题
<!-- nonllis:session 46 -->

- **Date**: 2026-12-28 · **Task**: 12-28-daily-audit-remediation · **Branch**: `main`
- 摘要　修复每日审计确认的 5 项代码问题和 12 项测试问题，完成全量验证、独立评审及复审。
- 提交　`388834e9bbece03b1f43c40fc2c50d3c3ec39222` fix: 修复 12-28 审计确认的 17 项问题
- 验证　mvn -B -ntp -Pcoverage clean verify 通过，1,069 项测试零失败、错误及跳过
- 验证　mvn -B -ntp -f nonchain-parent/pom.xml clean verify 通过，1,069 项测试零失败、错误及跳过
- 验证　python3 scripts/verify-modules.py 通过，校验 11 个 JAR、389 个类
- 验证　python3 scripts/test_verify_modules.py 通过，10 项
- 验证　git diff --check 通过
- 验证　python3 /tmp/nonchain-audit-mutations.vjgZGR/run-audit-mutations.py 通过，识别 7 项注入回归
- 验证　python3 /tmp/nonchain-audit-mutations.vjgZGR/run-boundary-mutations.py 通过，识别 5 项注入回归
- 复核　independent review (Codex /root/audit_review 与 /root/audit_final_review): 独立终审核对 PRD 全部 17 项、最终源码与测试差异、三处新增规范、全量构建与变异证据，验收通过。
- 记录　重排沿用 3 分钟预算，完整响应超时与线程中断均取消请求。
- 记录　超限的宿主参考和隐式委派值以固定说明整项替换，保留位置及委派元数据。
- 记录　委派取消用例用适配器类型定位检查入口。隔离对照证实单用准备计数可导致假通过。
- 记录　派发两次独立只读评审。首轮通过，补充规范后复验及终审通过。
- 记录　外部集成验证范围为 Reactor 本地夹具。


## Session 47: 发布 1.0.1 本地补丁版本
<!-- nonllis:session 47 -->

- **Date**: 2026-12-28 · **Task**: 12-28-release-1-0-1 · **Branch**: `main`
- 摘要　发布 1.0.1 本地补丁版本：统一 22 个 POM 版本与 SCM 标签属性、更新 CHANGELOG 和发行文档，产出可复现的本地 Maven 分发包。
- 提交　`a16d2f03e2c2e93fe536fda6a63776413831ace3` chore: release 1.0.1
- 验证　mvn -B -ntp -Pcoverage,release clean verify passed（工作区与 git archive 干净导出树各执行一次，17 个模块全部通过）
- 验证　mvn -B -ntp -f nonchain-parent/pom.xml clean verify passed（父工程独立构建通过，Model-only 输出正常）
- 验证　python3 scripts/verify-modules.py passed（版本 1.0.1 模块边界与字节码引用核对通过）
- 验证　python3 scripts/test_verify_modules.py passed（模块检查器单元测试全部通过）
- 验证　python3 scripts/test_local_docker.py passed（容器脚本单元测试全部通过）
- 验证　python3 scripts/test_package_release.py passed（在 release 构建后按序执行全部通过）
- 验证　python3 scripts/package-release.py 与 sha256sum 双层摘要校验 passed（内外两层摘要核对一致）
- 验证　bash integrations/nonchain-jdbc/test-jdbc.sh -o passed（MySQL 与 PostgreSQL 真实存储契约及多用户测试通过）
- 验证　bash integrations/nonchain-elasticsearch/test-elasticsearch.sh -o passed（Elasticsearch 真实实例测试通过，临时容器均已回收）
- 验证　隔离 Maven 仓库消费验证 passed（model-only 离线构建与 BOM 多模块消费应用编译及类加载来源核对通过）
- 验证　git diff --check passed
- 复核　independent review (acp_delegate runId del_76sys2_u4gh (/tmp/acp-delegate/del_76sys2_u4gh.out)): 独立只读评审范围覆盖本次全部发版文件、CHANGELOG、发行文档与验证证据，结论为通过（报告首行 DONE PASS）：各 POM 版本与 SCM 标签一致，文档链接与历史版本说明核对无误，产品源码与部署配置未改动，验证日志与分发包摘要属实。评审提出的两条补充建议均已落实并在干净源码导出树上复验通过。
