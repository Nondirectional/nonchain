# P7-02 多用户 Personal Agent 端到端验收

Tier: large

## Goal

在真实 Agent 运行时上执行重构计划的五项最终验收。证明同名会话的模型输入、资源、子代理和进度分别属于已认证用户，并在会话持久化、摘要、审批与失败情况下保持这条边界。

## Requirements

- 以 `docs/overview/refactor-1.0.md:69,245–256`、`docs/overview/test-migration-1.0.csv:23,45–46` 和 `nonchain-agent/README.md:83–118,379–493,531–664` 为依据。三项旧行为逐一落实到 `examples/integration-tests`。原匿名分支改用第三个已认证身份，默认遥测只记录元数据。
- 同一个 `AgentSpec`、`AgentRuntime`、模型与 JDBC 存储服务两个私密用户的同名会话。用屏障同时进入模型和并行工具，在后台队列中切换显式继承资料与默认不继承的子任务次序。给每个身份独立历史、资料、资源、进度和输出通道，验证每次真实访问的身份与 Trace 归属。
- 重开 JDBC 适配和宿主偏好存储，在同租户异用户、异租户同用户和不同 Agent 下验证读取、拒绝写入、来源和版本。冲突时保留已执行操作，不发布成功，不自动重试或覆盖竞争方。
- 受控模型和合成数据覆盖两次压缩、摘要失败、摘要输入超限、排队与交付时撤权、重复批准。同一场景切换同步和流式、Trace 开和关，逐项检查运行 ID、唯一终态、总用量、敏感内容范围和副作用次数。
- 在 H2 与本机临时 MySQL、PostgreSQL 上复验。`integrations/nonchain-jdbc/test-jdbc.sh` 沿用本机套接字与回环端口约束。驱动和夹具仅供测试。更新证据、文档、路线图和项目规范。不新增通用生产存储、外部模型调用、真实邮件、远程操作或 0.x 数据处理。

## Acceptance Criteria

- [x] 三个指定方法在共享同名会话、父工具四路屏障、排队子代理和第三个已认证用户上通过。并发访问前后资源一致，重开会话和父子 Trace 无跨用户、跨租户可见性，进度与正文不混用。
- [x] 同一用户跨会话召回偏好，拒绝同租户其他用户和异租户复用身份读取或更改。版本、来源与实际提交一致。回答后的竞争写入不会出现提前成功、重复记忆或重放工具。
- [x] 预算、压缩、排队撤权、交付撤权、重复批准各有计数和失败断言。同步和流式与两种 Trace 配置交叉检查终态、ID、用量和隐私标记。
- [x] H2、MySQL、PostgreSQL 上验证重新打开后的持久化，原 JDBC 契约无回退。四组配置及高并发重复验证，驱动不进入生产依赖，临时资源清理完成。
- [x] 全量回归、历史映射、严格编译、文档链接、独立评审和规范复审通过。

## Plan

各片先写验证，再实现并执行。`test 名称` 代表从仓库根目录运行 `mvn -o -B -ntp -f nonchain-parent/pom.xml -pl :integration-tests -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=名称 test`。

1. 40 分钟。配置应用层测试依赖与临时 JDBC 数据源，建立同步、流式两种可计数的模型和运行观测。执行 `test PersonalAgentIsolationTest` 的同名和并行工具用例。
2. 45 分钟。共享模型、屏障、队列与子代理、事件和父子 Trace 完整归属，执行 `test PersonalAgentIsolationTest` 并按不同线程并行度复验。
3. 40 分钟。测试专用偏好存储、重新打开、跨身份拒绝与冲突。执行 `test PersonalAgentStorageTest`，对照实际数据库版本和应用事件。
4. 40 分钟。预算、压缩、撤权和审批，执行 `test PersonalAgentControlsTest`，重复同步、流式与 Trace 组合。
5. 40 分钟。`bash integrations/nonchain-jdbc/test-jdbc.sh -o` 验证两种真实数据库，检查 XML、失败与清理。`test PersonalAgent*Test` 并核对迁移清单。
6. 45 分钟。补全验收记录、文档和 `git diff --check`，运行父工程及根 JDK 11、17、21 全量回归、隔离 BOM 消费与严格编译。独立评审后更新规范，核验并独立复审，再作本地提交和归档。
