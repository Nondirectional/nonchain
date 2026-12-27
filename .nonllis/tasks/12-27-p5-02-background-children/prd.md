# P5-02 后台子任务排队、控制与单次交付

Tier: large

## Goal

让父运行能按并发上限调度后台子任务，查询、等待和转向，确保每个结果只交付一次，超时或取消后不遗留排队任务。

## Requirements

- 按 `docs/overview/refactor-1.0.md:52,181–183,202–206,219` 和 `docs/examples/target-api-1.0.md:167–189` 推进。范围限于 1.0 Agent、相关测试、示例、规范和迁移记录。保留 0.x，不访问线上服务。完整撤权组合留给 P5-03，人工审批留给 P5-04。
- 在 `AgentRuntime.java:110–157` 增加每个父运行的后台并发上限和等待超时。默认并发 1，等待 60 秒。后台排队与并行工具、异步父运行的名额分开，前台委派维持现有行为。
- 在 `ChildRuns.java:14–95`、`ChildTask.java:144–192` 和 `RunEngine.java:179–191` 管理队列、完成和退出。等待使用单调时钟。父任务收集结果共用一个截止时间，超时封住本批余下的排队任务并通知在途工作停止，保留已完成的结果。父级取消、预算耗尽或异常退出时也要清理，等工作实际退出再发布父终态。
- 在 `DelegationCatalog.java:13–14`、`ToolDiscovery.java:61–68` 和 `ToolExecutor.java:80–140` 接入已保留的查询和转向入口。按工具和目标分别授权，只操作本次父运行登记的后台记录。等候、拦截或跨线程后复核权限及取消信号。转向计入子任务下一轮预算。
- 显式获取和隐式收集使用同一消费状态。查询未完成的任务不占用最终结果。按原调用位置配对，重复获取不返回正文。保留 P5-01 的历史授权、终态、用量、Trace、回执保护和私密边界。
- 对照 `docs/overview/test-migration-1.0.csv` 第 20、27–29、33–34、115–117、121–123、138 行的 13 项逐一记录新断言。验收后同步 README、迁移说明和路线图。

## Acceptance Criteria

- [x] 并发上限 1 和大于 1 均有确定性测试。按入队顺序补位，两个父运行互不占用名额，乱序完成仍按原调用回填。非法参数在构建时拒绝。
- [x] 查询、显式等待、重复获取与隐式收集交叉时结果最多交付一次。非成功终态和拒绝不能变成成功。未授权和其他运行的记录不会被操作或泄露正文。
- [x] 排队中及运行中接受的转向各生效一次。超限的下一次请求零发送。进度订阅者抛错不影响执行，同名任务各有独立关联。
- [x] 超时或父级退出后未启动的任务零调用，活动工作收到停止信号，终态之后无队列、回调或新发送。覆盖只有待处理记录时的有界等待、取消后新请求资料隔离和已完成结果保留。
- [x] 13 项迁移、P5-01 及跨模块用例、严格编译、示例与独立消费、三套 JDK 回归和独立评审全部通过。

## Plan

在仓库根目录执行，下文以 `agent` 表示 `mvn -o -f nonchain-parent/pom.xml -pl :nonchain-agent -am -Dsurefire.failIfNoSpecifiedTests=false`。

1. 35 分钟，完成运行时配置与每个父运行的队列，验证 `agent -Dtest=BackgroundQueueTest,ChildProgressTest test`。
2. 45 分钟，接入控制工具发现、记录归属与转向，验证 `agent -Dtest=BackgroundQueueTest,ChildRunBudgetTest,ToolAuthorizationTest test`。
3. 45 分钟，整合显式等待、轮询、单次交付和历史授权，验证 `agent -Dtest=BackgroundDeliveryTest,ChildRunContextTest,ChildInterceptorsTest test`。
4. 45 分钟，处理超时、退出与取消，验证 `agent -Dtest=ChildCancellationTest,ChildProgressTest,BackgroundQueueTest test` 和 `mvn -o -f nonchain-parent/pom.xml -pl :integration-tests -am clean test`。
5. 40 分钟，对齐 13 项断言和示例，执行 `mvn -o -f nonchain-parent/pom.xml clean verify`、JDK 11、17、21 的 `mvn -o clean verify`、旧 Agent/Graph/State 回归、严格编译、独立 BOM 消费、`git diff --check` 与独立评审。按发现复验和复审。
