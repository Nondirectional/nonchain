# 会话边界与迁移证据

- `docs/overview/refactor-1.0.md:41-42,153-158,209-225` 用四元归属隔离会话，版本化追加是相邻的 P4-02，长期记忆只使用前三项。目标用法见 `docs/examples/target-api-1.0.md:114-140`。运行时由宿主显式配置会话存储。
- 现有 `nonchain-agent/src/main/java/io/github/nondirectional/nonchain/agent/SessionKey.java` 已保留身份、Agent 与外部会话名。该目录下 `Session.java` 和 `Transcript.java` 提供不可变快照，`AgentRuntime.createRun` 始终给出空历史，`RunState` 直接复制传入的历史。同步和异步都在 `RunEngine` 开始运行。加载应在准入和绑定监听器之后进行。拒绝提交或排队期间取消不应访问存储。
- `docs/overview/test-migration-1.0.csv:53,56-57,353,356-358,385-387,391,393-394,400,404-406` 共 17 条，要求覆盖默认关闭、批量填入、清理、隔离与快照不可变。旧写入与覆盖的两项变更在 P4-02 验收。内存实现的删除仍需避免旧快照在清空后恢复写入能力。
- 旧断言位于 `chain/src/test/java/com/non/chain/` 下 `memory/InMemoryChatMemoryStoreTest.java:13-82`、`memory/MessageWindowChatMemoryTest.java:15-61,131-187`、`memory/TokenWindowChatMemoryTest.java:15-27,100-153` 和 `agent/AgentMemoryTest.java:138-163`。保留行为重点是清理仅针对所选键，调用方不能修改已存消息，未配置存储时不会跨请求自动注入历史。
