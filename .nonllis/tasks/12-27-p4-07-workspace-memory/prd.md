# P4-07 受限工作空间与跨会话偏好

Tier: large

## Goal

让共用一套 Agent 定义与运行时的用户拥有隔离的工作空间和可修正、可遗忘的长期偏好。授权、来源与版本都从宿主运行上下文取得，不能从模型参数改写身份。

## Requirements

- 落实 docs/overview/refactor-1.0.md:47,201-205,210-227,249-253、docs/examples/target-api-1.0.md:114-140 和 docs/overview/personal-agent.md:5-38,62-87。只修改 1.0 的 nonchain-agent、必要的集成验证、说明、路线图、任务材料和对应规范。保留 0.x，不读取或挂载用户本机目录，不建设线上持久服务，不实现 P5 的委派和审批。
- 通过宿主绑定的资源和 RunContext 按租户、用户、Agent 限制读写，跨会话共享。同名会话、路径、偏好或复用用户标识不能突破归属。提供可替换的工作空间和长期记忆接口、进程内参考实现。文件仅允许规范的相对逻辑路径。区分读取、列表、写入、删除与偏好读写权限。
- 以不可变快照读取，按预期版本原子更新。删除和遗忘不得使过时的版本重新有效。记忆保留来源会话、运行和版本，不能把系统提示或摘要自动写入长期记忆。通过单独授权、标明副作用的工具保存偏好，禁止因下一轮失败或会话冲突自动重复操作。
- 宿主明确选取参与上下文的文件与偏好。以非可信资料加载，私密模式先于首次访问生效。工具参数不含资源或可信身份。事件、Trace、诊断和默认字符串不泄露正文或凭据。用户已授权业务输出和正式会话回放仍按原契约。

## Acceptance Criteria

- [x] 两位用户共享 Agent 和 Runtime，在 home 并发写入绿茶、咖啡，切换 new 会话准确召回，不加载原会话。另一租户同用户、另一 Agent 及伪造身份字段无法读取或改变原数据。
- [x] 工作空间读写、列表、路径拒绝、版本冲突、删除后重建均受限。多请求同时改同一偏好，只有一个预期版本成功。来源准确，修正与遗忘生效且其他用户不受影响。
- [x] 独立授权、撤权、取消、恶意文件内容、工具重放、会话提交冲突、动态快照、私密事件与 Trace 有回归。实际处理次数、最终数据、版本、记录和终态一致。
- [x] 在途迁移映射、示例、严格编译、BOM 消费、隔离根构建、压力测试和独立只读评审通过。

## Plan

1. 40 分钟内定义存储边界和进程内条件更新，实现工作空间与长期记忆，执行 mvn -o -f nonchain-parent/pom.xml -pl :nonchain-agent -am -Dtest=WorkspaceTest,LongTermMemoryTest -Dsurefire.failIfNoSpecifiedTests=false test。
2. 40 分钟内接入私密读取、用户可编辑资料和单独授权的副作用工具，验证目标示例与提交冲突，执行 mvn -o -f nonchain-parent/pom.xml -pl :nonchain-agent -am clean test。
3. 35 分钟内核对路径、撤权、私密边界、并发和版本，补齐说明和可运行示例，执行 mvn -o -f nonchain-parent/pom.xml -pl :integration-tests -am clean test。
4. 40 分钟内完整执行 mvn -o -f nonchain-parent/pom.xml clean verify、根工程多 JDK 回归、静态检查、独立消费与只读评审，改动后复验并独立复审。
