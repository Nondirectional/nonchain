# P2-03 通过 RunHandle 控制单次运行

Tier: large

## Goal

让宿主从运行开始就能接收进度，随时查询、等待、转向或取消指定运行，同时复用已有的唯一终态与模型循环。

## Requirements

- 依据 `docs/overview/refactor-1.0.md:27,176-188`、`docs/examples/target-api-1.0.md:125-135,181-189`，提供 `AgentRuntime.start(spec, request, listener)` 和 `RunHandle`。保持同步入口。使用 Java 21 虚拟线程，启动前绑定进度接收者，取消和转向仅作用于句柄所代表的运行。
- `subscribe` 支持追赶已发布的进度和解除订阅。每个订阅按发布顺序接收同一运行的元数据，包括启动与唯一终态。`await` 可重复等待，`status` 和 `runId` 可随时查询。
- 按 `docs/overview/test-migration-1.0.csv:112` 将仅后台子代理能转向改为任意单次运行可转向，使用 `RunHandleTest` 验证并发的两个独立运行。转向以用户消息进入下次请求，维持工具成组配对、步数上限和预算。P5 接入真实父子委派后复核权限收窄与交付。
- 复用宿主取消信号，受理取消后不再启动新步骤。补运行示例与路线图，只勾选 P2-03。排除完整 Trace、资源池配置、生产工具、持久化、父子调度和审批、真实服务、0.x 修改。

## Acceptance Criteria

- [x] 快速结束与故意阻塞的模型都能观察第一个进度和唯一终态，迟到订阅不缺失、不重排、不重复。解除订阅和监听器异常与其他订阅隔离。
- [x] 多次等待得到同一结果，查询状态和 ID 与事件一致。已终止的句柄拒绝取消和转向，运行线程上的回调不会因等待自身而死锁。
- [x] 通过屏障验证并发运行、同步和流式路径、取消与正常返回竞态。句柄取消与外部取消任一生效都阻止后续步骤，保留已完成步骤和可用正文。
- [x] 转向按收到的顺序进入指定运行下一轮，包含原本会正常结束的回答。限额不会被转向绕过。目标迁移、严格编译、示例、文档与三套 JDK 构建验证通过。

## Plan

1. 35 分钟内建立进度分发、订阅和等待契约，运行 `mvn -f nonchain-parent/pom.xml -pl :nonchain-agent -am clean test`。
2. 40 分钟内接入虚拟线程、转向与取消，分同步/流式验证 `RunHandleTest`。
3. 40 分钟内加入并发、终态竞态和异常测试，重复 `RunHandleTest`、`RunTerminationTest` 与 `RunIsolationTest`。
4. 35 分钟内编译运行示例，执行严格编译、`jdeps`、`clean verify`、文档及差异检查，交独立评审。
