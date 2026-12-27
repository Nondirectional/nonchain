# 运行上下文与工具权限

在 `AgentRuntime.builder().authorization(policy)` 配置 `ToolAuthorization`。默认拒绝。策略根据 `ToolAccess` 作决定，可能并发、重复调用，需读取当前权限。工具描述可见之后仍有机会撤销执行权限。

## 谁提供身份与资源

宿主认证后创建 `RunIdentity(tenantId, userId)`，为每次调用单独设置 `RunRequest` 的身份、会话和用户输入。需要连接工作空间或数据源时，用 `ResourceKey.of` 定义类型安全的键，再调用 `resource(key, value)` 绑定已核验归属的资源。

处理器通过 `ToolContext` 获取资源。策略使用 `access.context().identity()` 和 `access.context().session()`，不能用模型、消息或参数中出现的用户标识替换宿主身份。资源绑定随运行传递，句柄由宿主管理。详见[运行资源测试](../../nonchain-agent/src/test/java/io/github/nondirectional/nonchain/agent/HostResourcesTest.java)。

## 在哪里复核

| 时点 | 可用信息 | 处理方式 |
| --- | --- | --- |
| 发现工具 | `discovery()` 为真，参数为空，若声明了候选则逐个提供 `target()` | 只向模型公开当前允许的名称和候选，异常时隐藏 |
| 模型返回调用 | 原始业务参数、待执行值、目标、本轮发现快照 | 校验本轮确实见过该目标，检查当前授权。构造器改变目标时拒绝 |
| 拦截器、排队和审批之后 | 当前权限、实际参数、取消状态、委派记录归属 | 再检查后才启动处理器。审批结果只用于对应一次请求 |
| 交付结果 | 当前读取权限和具体子运行标识 | 撤权后不把已完成的私密内容交给父运行。保留已有副作用的状态 |

例如天气工具的城市候选为杭州和上海，而用户只能查询杭州。发现时只向模型提供杭州，模型伪造上海的请求也不能执行。完整实现见[按身份和城市授权](../../nonchain-agent/README.md#让宿主决定哪些工具可以执行)。

## 写操作与审批

`withSideEffects()` 使框架记录操作状态。宿主应持久保存幂等标识和回执，并在外部服务内再次核验权限。`RETURNED` 表示处理器已返回，真实业务结果以目标服务为准。`UNKNOWN` 时先查外部状态，避免重放。

用 `requiringApproval()` 配合运行时 `approvalHandler` 处理单次授权。宿主核对身份、来源、步骤、动作位置、目标、原始参数和绑定值。等待期间 `RunHandle.status()` 可观察到 `WAITING_APPROVAL`。拒绝、取消、权限变化或旧决定重放都不能发起这次敏感写入。审批通道用于仍在运行的进程，重启恢复需由宿主自行设计。

[审批与委派示例](../examples/target-api-1.0.md#08-子代理委派与审批)只使用内存信箱。更完整的错误分类与并发检查见[单次审批](../../nonchain-agent/README.md#让人批准敏感操作)及[多用户验收](../../examples/integration-tests/README.md)。
