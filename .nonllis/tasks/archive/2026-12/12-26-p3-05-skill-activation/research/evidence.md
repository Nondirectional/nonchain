# 旧行为和注入边界

- `docs/examples/target-api-1.0.md:93-112` 使用 `Skill.of(name, description, supplier)`、`AgentSpec.skills` 和 `maxParallelTools(2)`。一次响应混合天气、路况、未发现的发信工具和简报 Skill，完成整组配对之后才注入指令。
- `chain/src/main/java/com/non/chain/agent/Agent.java:949-989,1972-1986` 在加载正文前授权。Skill 有自己的激活通知和注入位置，不走普通处理器的前后置回调。旧保留名称见 `chain/src/main/java/com/non/chain/tool/ToolRegistry.java:31-35`。
- `chain/src/test/java/com/non/chain/agent/AgentSkillTest.java:38-358` 核对确认消息、角色及降级、事件、冲突和多轮保留。`ToolAuthorizationTest.java:238-264` 要求拒绝后无正文泄漏。`chain/src/test/java/com/non/chain/skill/SkillRegistryTest.java:22-181` 覆盖定义校验、注册、查找和顺序。
- 1.0 的 `ToolDiscovery` 按轮发布可见 Schema。`StepExecutor` 同时检查模型公开能力与配置。`RunState` 负责逐个记录结果，`RunRecorder` 按原始消息角色录制。临时注入不得被误录为原始用户输入，也不能写回历史。

- P3-04 的终审指出并发进度文档存在歧义。当前 `RunEvents.Cursor` 只保证同一订阅串行消费，线程可以变化。本项激活事件测试要覆盖同一订阅跨线程、无并发交付，规范随之澄清。
