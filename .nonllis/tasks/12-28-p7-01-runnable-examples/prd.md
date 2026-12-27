# P7-01 十个可运行的 Java 21 应用

Tier: large

## Goal

将 P0 的十个目标场景逐个落到普通 Java 入口，开发者可选择一个场景运行，也能用构建同时核对最小依赖、预期输出与失败边界。

## Requirements

- 以 `docs/overview/refactor-1.0.md:68,94–110`、`docs/examples/target-api-1.0.md:10–247`、`docs/overview/module-boundaries-1.0.md:7–25` 为基准。替换草案签名，保留十个场景的输入、正常结果、出错行为和可定位的锚点。每项可独立执行，有明确命令和预期结果。
- `examples/quickstarts` 按直接依赖分为五个 Maven 应用模块。使用 BOM，01 仅 `openai`，02–03 仅 `model`，04–08 仅 `agent`，09 仅 `workflow`，10 仅 `document` 和 `rag`。构建校验仓库内的传递依赖。应用不入 BOM 和发布仓库。通过 `nonchain-parent` 聚合构建并在仓库外用已安装的库复验。
- 场景 01 使用仅监听回环地址的兼容端点，其他场景使用宿主实现的确定性模型、合成数据和可计数工具。工具调用、授权、并发、压缩、审批、工作流和检索都执行实际框架代码。失败用例必须能证实无额外发送、无越权交付和无意外副作用。
- `examples/integration-tests` 组合 Workflow 和 Agent，按运行 ID、节点步号和工具位置关联父子运行。验证同名节点与脱敏 JSON，覆盖 `docs/overview/test-migration-1.0.csv` 第 196、479、480 行。两个生产模块保持现有依赖方向。
- 同步示例文档、映射、路线图和项目规范。真实数据库上的多用户综合验收由 P7-02 完成，清理旧入口、旧数据迁移、发布和调用外部模型不在本项。

## Acceptance Criteria

- [x] 十个 Java 入口和单项命令可用，默认构建验证每项实际输出与错误路径。仓库外应用按五组独立解析 BOM，生产类路径无测试工具，依赖与最小声明一致。
- [x] 01–03 验证一次回答、认证失败净化、图片与增量用量、能力缺失或流中断、结构化输出正常解析与两类不同错误。
- [x] 04–08 验证工具循环与上限、并发完成顺序和 Skill 隔离、多用户偏好与写入冲突、两次压缩与超限停止、委派等待和转向、审批去重、撤权、拒绝与取消。
- [x] 09–10 验证工作流两条路径、节点失败、计步上限、版本重试、排序后的引用及授权范围内空命中。三项历史追踪用例由应用层完整接续。
- [x] 完整构建、专项重复、文档链接和两次独立检查均通过。

## Plan

根目录执行。以下 `test 模块名 测试名` 表示 `mvn -o -B -ntp -f nonchain-parent/pom.xml -pl :模块名 -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=测试名 test`。各片先建立验收，再实现并验证。

1. 40 分钟。五个独立依赖组合和 01–03，执行 `test quickstart-openai OpenAIExamplesTest`、`test quickstart-model ModelExamplesTest`。
2. 35 分钟。04–05 工具和 Skill，执行 `test quickstart-agent ToolExamplesTest`。
3. 40 分钟。06–07 个人偏好、会话、预算和压缩，执行 `test quickstart-agent ContextExamplesTest`。
4. 45 分钟。08 委派、等待与审批，执行 `test quickstart-agent ApprovalExampleTest`，多轮复验。
5. 35 分钟。09–10 独立的工作流与文档问答，执行 `test quickstart-workflow WorkflowExampleTest`、`test quickstart-rag RagExampleTest`。
6. 45 分钟。工作流及 Agent 组合追踪，执行 `test integration-tests WorkflowAgentTraceTest`，覆盖 CSV 三行。
7. 45 分钟。文档、单项命令、独立安装消费和传递依赖反例，`mvn -o -f nonchain-parent/pom.xml clean verify`、根 JDK 11/17/21 全量回归、严格编译、依赖与链接、`git diff --check`。独立评审后核对规范，再验证和独立复审，最后本地提交与归档。
