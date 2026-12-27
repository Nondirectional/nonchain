# P5-01 统一前台与后台委派的子运行

Tier: large

## Goal

让父任务通过受授权的目标发起独立子 Run，同步委派等待真实结果，后台委派先返回任务标识，在父任务结束前安全收集结果。两者使用同一执行引擎。

## Requirements

- 落实 docs/overview/refactor-1.0.md:51,150-206,221-227、docs/examples/target-api-1.0.md:167-189 与 docs/overview/test-migration-1.0.md:55。提供不可变委派定义、父子关联、选择性继承、子策略、交付复核、预算与 Trace。改动限于 1.0 Agent、跨模块验证、相应文档、规范及迁移表。
- 按 docs/overview/test-migration-1.0.csv 的 P5-01 38 项，覆盖命名校验、重复与嵌套、共享或覆盖模型、独立限制和授权后的实际工具。保留父级前置拦截，子拦截器仅影响子工具。拒绝、取消和非成功终态不可经后置改写成成功。
- 父子身份关联来自宿主，子运行只使用原资源或其子集。权限取父子策略交集。默认不传父资料。宿主可以按目标选择动态资料及经过过滤的历史，禁止自动传递系统指令、通知和未配对工具。选择恢复时用子会话键加载和追加，历史不保存快照。父任务取消或不再继续时停止未完成的任务。
- 子模型沿用私密限制，按自身声明和窗口预检。父请求计入授权后的委派 Schema 和新增结果。父子总用量按实际调用各计一次，缺失保持未知。关联信息不依赖 Trace 开关，不能借关联 ID 取得跨用户或已撤权的正文。
- 本项只实现委派的共同执行基础、前台等待、后台启动与隐式交付。P5-02 完善可配置排队并发、超时、显式控制与交付，P5-03 做完整撤权与伪造记录回归，P5-04 接审批。保留 0.x，不访问在线服务。

## Acceptance Criteria

- [x] 不可变定义、两种调用、父子运行 ID、作用域、权限交集、定向继承、身份、资源和来源信息都有断言。目标不可伪造，未获授权不启动。
- [x] 模型窗口、工具、Skill、实际终态、真实用量、隐私与 Trace 关联在成功和异常路径一致。只有已授权的业务结果交付，父任务不能先报告成功。
- [x] 后台等待或父请求提前退出时没有重复结果或重复执行。跨模块验证确认子模型第二次准备后被父级超限取消，只有一次真实发送。
- [x] 38 项迁移逐项核对，严格编译、回归、示例、BOM 消费和独立评审通过。

## Plan

1. 40 分钟内建立不可变委派定义和本轮发现，执行 mvn -o -f nonchain-parent/pom.xml -pl :nonchain-agent -am -Dtest=DelegationDefinitionTest -Dsurefire.failIfNoSpecifiedTests=false test。
2. 45 分钟内通过同一 RunEngine 创建并运行前台子任务，完成结果与授权边界。执行 ChildRunTest、ChildInterceptorsTest 和原有工具用例。
3. 45 分钟内接入资料继承、历史与 Skill、权限收窄和会话恢复，执行 ChildRunContextTest、ChildSkillTest 和 ChildRunPrivacyTest。
4. 45 分钟内实现后台启动、隐式交付、取消收束与父级再次预算，执行 ChildRunBudgetTest、ChildProgressTest，复跑 mvn -o -f nonchain-parent/pom.xml -pl :nonchain-agent -am clean test。
5. 40 分钟内校验父子 Trace、用量与真实协议，执行 mvn -o -f nonchain-parent/pom.xml -pl :integration-tests -am clean test。
6. 40 分钟内核对迁移映射、规范和可运行示例，执行 mvn -o -f nonchain-parent/pom.xml clean verify、根工程多 JDK 回归、静态与独立消费检查、独立评审。修复后复验与独立复审。
