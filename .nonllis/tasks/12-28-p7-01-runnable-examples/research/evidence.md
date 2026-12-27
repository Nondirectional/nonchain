# P7-01 调研

| 依据 | 决策与验证 |
| --- | --- |
| `docs/examples/target-api-1.0.md:3–65,67–189,191–247`、`docs/overview/module-boundaries-1.0.md:13–25` | 十个场景有五种依赖组合。分开编译，逐个核对正常与失败行为。保留原锚点供路线图和模块边界链接。 |
| `examples/model-only/pom.xml:6–86`、`examples/integration-tests/pom.xml:11–64` | 现有模型应用已验证独立 BOM 和 Enforcer。跨模块组合继续放到 integration-tests 的 test 范围，十个入口不依赖该组合模块。 |
| `nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ContextCompactionTest.java:75–121`、`DelegatedApprovalTest.java:22–64` | 使用真实压缩和委派策略，按请求体内容估算并核对调用次数。审批、转向、后台排队和撤权需要受控的时序。 |
| `chain/src/test/java/com/non/chain/flow/GraphTraceTest.java:172–208` 与 `chain/src/test/java/com/non/chain/trace/TraceE2ETest.java:99–223` | 保留父子关系和导出链，使用真实 Agent、子代理和工具。旧实现依赖公共 Tracer 与反射。1.0 需要应用组合两个独立模块。 |
| `nonchain-workflow/src/main/java/io/github/nondirectional/nonchain/workflow/WorkflowTrace.java:17–28,49–63` 与 `nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/ChildTraceTest.java:19–78` | 以节点上下文、作用域限定的运行记录和父工具位置关联。局部跨度 ID 不能跨运行单独作键。 |
| 独立 Maven 消费试验 | 临时父子项目使用已安装的 `nonchain-bom` 和 `nonchain-model`，`-pl :demo -am -DskipTests -Dexample=Hello verify` 只执行选中子模块的入口一次。父项目跳过入口，场景选择由脚本映射，普通验证不启动该配置。 |

## 逐项迁移

按 CSV 行号对照原方法。目标方法由本地和隔离的 JDK 21 报告共同核对。

| 行 | 目标测试 | 行为 |
| --- | --- | --- |
| 196 | `WorkflowAgentTraceTest#nodeBodyAgentInheritsNodeSpanAsParent` | 保留行为。工作流节点调用 Agent 时保持父子链路，工作流模块无需依赖 Agent |
| 479 | `WorkflowAgentTraceTest#flowAgentSubAgentToolFullNestingSingleTree` | 保留行为。验证工作流、Agent、子任务和工具跨模块关联与脱敏导出 |
| 480 | `WorkflowAgentTraceTest#jsonExportContainsAllSpanTypes` | 保留行为。验证工作流、Agent、子任务和工具跨模块关联与脱敏导出 |

## 实施与验收证据

- 各片先针对缺失入口编译对应测试，再完成实现。组内验证 `mvn -f nonchain-parent/pom.xml -pl :quickstart-openai,:quickstart-model,:quickstart-agent,:quickstart-workflow,:quickstart-rag -am verify` 通过。应用 01、02–03、04–08、09、10 分别通过 1、3、13、2、2 项。`bash examples/quickstarts/run.sh 08 -o` 核对原动作、修订、审批拒绝、取消与撤权。首次排队示例遗漏子代理独立指令，已按 `Delegation` 契约补齐。三组 Agent 测试在虚拟线程调度并行度 1、2、8 下各通过 16 轮。
- `WorkflowAgentTraceTest` 四项通过。节点捕获上下文后在应用层关联，真实委派位于父工具组第二位，和兄弟步骤、跨运行同号跨度可区分。额外检查录制关闭、并发重复节点、交换父子归属无法查询以及仅结构 JSON 往返。
- `docs/examples/target-api-1.0.md` 的十个小标题保留原锚点，每个链接指向完整 Java 入口和测试。独立应用复验时把 `examples/quickstarts` 复制到仓库外，使用隔离安装的库，执行 `mvn clean verify dependency:tree -Dscope=runtime`，并按每个模块的运行时类路径逐个启动 `main`。在每组的临时副本加入 `nonchain-testkit` 作为构建失败对照。
- 首轮完整验证确认 1.0 父工程 990 项，根工程三套 JDK 分别 628、628、1618 项。仓库内和仓库外的十个入口均已运行，五组传递依赖符合约束，额外引入 Testkit 均被拒绝。终端输出复核后补充查询与回填顺序、压缩前后的估算和审批等待状态，整套重新验证。
- 首轮独立评审通过后采纳一项测试建议。在仓库外将子运行错误地挂到同一步首个普通工具下，原有类型链断言连续三轮仍通过。增加对第二个委派工具实际跨度编号的独立断言后，同一错误副本立即失败，正确实现的四项组合测试通过。测试另用实际叶子工具的运行 ID 定位子运行根，避免用待验证的关联推导期望值。
- 终审后补齐原单节点测试的数量约束。在仓库外注入一个多余节点，原断言连续三轮未识别。现在分别核对一个工作流根、一个节点和父子运行的跨度总数，同一副本因检测到两个节点失败。
