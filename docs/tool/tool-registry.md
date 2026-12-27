# 注册工具与检查冲突

0.x 的 `ToolRegistry` 在 1.0 中由声明、发现和执行三个环节承接。应用使用 `ToolCatalog` 保存定义，由 `AgentSpec` 共享，运行时按每次调用的身份和当前权限决定哪些工具可以使用。

| 用途 | 入口 | 顺序与错误 |
| --- | --- | --- |
| 注册多个[显式工具](fluent-api.md) | `ToolCatalog.of(first, second)` | 保留传入顺序，重复名称导致构建失败 |
| 扫描一个[注解服务](annotation.md) | `ToolCatalog.scan(service)` | 按工具名排序，类中没有直接声明的注解方法时拒绝 |
| 交给 Agent | `AgentSpec.builder().tools(catalog)` | 再次调用 `tools` 会替换整个目录。构建时检查与 Skill、委派入口的冲突 |
| 宿主检查注册结果 | `spec.tools().schemas()` | 列出全部注册描述，不代表某个用户的实际权限 |

## 一轮执行

先检查目标可见性，再把获准的描述放入模型请求。模型只返回名称、参数和调用 ID。运行时核对这一轮的发现结果、宿主身份和目标，校验参数后调用处理器。被拒绝的动作也有配对的工具回执，其他并行动作可以继续。参见[授权与撤权](run-context-authorization.md)。

宿主按 `ToolResult` 区分 `Success`、`Denied`、`Failed`、`Cancelled`。业务结果中也可能出现错误码字符串，用字符串相等判断成败会误判。需要同时提供并行工具和 Skill 时，运行[示例 05](../examples/target-api-1.0.md#05-并行工具与-skill)，观察执行顺序与回填顺序的区别。
