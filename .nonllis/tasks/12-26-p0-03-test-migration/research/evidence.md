# 测试基线

基线 `22c377b`。P0-02 在 JDK 11、17、21 的全量构建均得到 74 个测试套件、628 项测试。四个含测试模块分别为 `chain` 493 项、`chain-document` 101 项、`chain-mysql` 和 `chain-postgres` 各 17 项。旧的 `chain-example` 与 `chain-elasticsearch` 不含本次执行的测试方法。

`chain/src/test/java/com/non/chain/agent/` 中 `AdvancedFakeLlm.java`、`FakeRunLlm.java` 和 `TestText.java` 只提供测试辅助能力。`AgentContextConcurrencyTest.java:30` 同时覆盖旧入口和隔离，`AgentTokenBudgetTest.java:171` 检查工具不重放，`flow/StateSnapshotTest.java:24` 检查状态隔离。既有方法内的多个断言不能机械地按类名统一处理。
