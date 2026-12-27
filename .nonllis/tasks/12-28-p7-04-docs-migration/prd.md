# P7-04 统一 1.0 文档并演示旧数据核验

Tier: large

## Goal

让新用户按当前仓库从零构建、选用模块、运行应用，让 0.x 使用者明确编译和数据迁移边界。用可执行演示验证不会把旧的不可见消息、归属不明的历史或不完整的工具组交给模型。

## Requirements

- 以 `docs/overview/refactor-1.0.md:71,76–110`、`docs/overview/module-boundaries-1.0.md:90–135`、`README.md:1–89` 与 `docs/overview/test-migration-1.0.csv:383` 为依据。根 README、安装、入门、架构、示例、导航和 `llms.txt` 指向真实的 Java 21 模块、BOM、命令和示例，按用途给出必要依赖与错误处理。
- 对照当前模块和源码检查 `docs/` 内所有页面，保留旧文档入口路径，区分历史设计、迁移说明与 1.0 现行约定。处理 0.x 待办入口的失效链接，保留历史可追溯性。区分 `start` 的调度、授权输出和模型的流式传输。保留原路线图任务顺序、验收条件和历史锚点。
- 新增 0.x 到 1.0 指南。覆盖坐标替换、移除的类型、编译与依赖、会话可见性和完整性、长期记忆、Trace、向量索引、并发版本、试迁移、校验和回退。处理原始数据需要宿主授权，本项只处理合成测试数据。
- 对照基线 `22c377b:chain/src/main/java/com/non/chain/memory/MessageSerializer.java:31–65,111–115`。在 `examples/integration-tests` 增加测试专用导入样例和 `LegacyDataMigrationTest`。验证受信记录与目标归属、逐条可见性依据和完整工具组。明确不支持的形状，未知时拒绝，整批成功才允许写入。生产编解码器不增加旧格式入口。
- 核对链接、锚点、Java 片段、依赖和仓库外消费，更新项目规范。P7-05 处理最终版本、变更日志和本地发布制品。禁止修改真实存储，禁止对外发布或调用远程模型。

## Acceptance Criteria

- [x] 第 383 行的原方法在应用级测试中有明确替代证据。缺失可见性字段仅在宿主外部核验该批次、归属及实际内容后导入。伪造归属、混合记录、界面提示、损坏数据和不可确认的记录不能导致部分写入。628 个来源和 618 条保留或主动变更行为均有可追溯定位。
- [x] README、安装和首次使用步骤在 JDK 21 和隔离 Maven 目录可复现。十个应用的最小依赖、运行及失败处理与索引一致。
- [x] 全部现行文档入口中的内部链接与锚点可达。文档使用真实类名、方法、模块和配置。历史记录可按版本回查。显式标记和隔离旧版说明。
- [x] 迁移指南区分源和目标数据，给出失败停止条件、核对步骤与恢复方案。新增完整 Java 示例均通过严格编译和适用的离线运行，未发起外部写入。
- [x] JDK 21 根与父工程、JaCoCo、模块边界、独立消费、文档及负例、规范核对、独立评审与复审全部通过。

## Plan

1. 40 分钟。先实现红灯用例，再添加测试范围导入样例，运行 `mvn -o -B -ntp -pl :integration-tests -am -Dtest=LegacyDataMigrationTest -Dsurefire.failIfNoSpecifiedTests=false clean test`。逐项检查归属、可见性、工具组、来源和版本。
2. 40 分钟。重写根说明、文档索引、架构、安装和入门，在隔离仓库执行 `mvn -o clean install`，编译首个 Java 程序并检查命令输出、运行时依赖和失败路径。
3. 45 分钟。核对模型、工具、Personal Agent、工作流、向量模型和示例。执行文档片段 `javac --release 21 -Xlint:all -Werror` 并检查十项应用链接和依赖。
4. 40 分钟。处理文档、检索、ES 及旧数据迁移指南。核对实际 API、旧版基线与 `LegacyDataMigrationTest`。对照索引检查模块间导航。
5. 40 分钟。更新 `llms.txt`、旧待办说明、路线图及迁移清单。遍历所有本地文档链接与锚点，检查 Maven 配置、关键命令、完整 Java 片段和独立应用。
6. 45 分钟。根与父工程 `clean verify`、`-Pcoverage`、`python3 scripts/verify-modules.py`、历史与新测试报告、链接和 `git diff --check`。按独立评审处理问题，更新规范并复审，完成本地提交与归档。
