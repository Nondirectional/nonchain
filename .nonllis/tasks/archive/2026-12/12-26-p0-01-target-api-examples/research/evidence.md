# P0-01 示例取材

基线为 `d520864`。场景顺序、最小依赖和运行边界取自 `docs/overview/refactor-1.0.md:94-253`。下面的 0.x 材料用于确定调用者要观察的行为。1.0 的候选签名保留在示例文档，运行验收见路线图 P7-01。

- 01–03 参照 `chain-example/src/main/java/com/non/chain/example/` 下的 `ImageInputExample.java:25`、`StreamingChatExample.java:24-34` 和 `StructuredOutputExample.java:18`。图文输入和增量显示可以合成一次请求。检查首尾大括号无法判断字段类型，需要分开演示解析错误和字段校验错误。
- 04–05 参照同目录的 `AgentLoopExample.java:108-130`、`SkillExample.java` 和 `docs/tool/run-context-authorization.md`，关注应用如何看到单步动作、乱序完成后的调用配对及拒绝码。
- 06–08 参照 `chain/src/test/java/com/non/chain/agent/` 下的 `AgentContextConcurrencyTest.java:30`、`AgentTokenBudgetTest.java:71,171`、`AgentContextDelegationTest.java:38,132,300`。检查同名会话隔离、边界预算、工具执行次数、子任务启动和交付时的授权。
- 09–10 参照上述示例目录的 `EasyWorkflowExample.java:37-117` 和 `GraphKnowledgeExample.java:64-74`。前者通过字符串键传递状态，后者展示检索上下文。目标示例需要让应用直接读取业务状态、错误节点和答案引用。
