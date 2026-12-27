# 多用户 Personal Agent 验收

这是 [1.0 最终验收场景](../../docs/overview/refactor-1.0.md#最终验收场景)的可执行测试。目录还包含 [Workflow 和 Agent 的组合追踪](src/test/java/io/github/nondirectional/nonchain/examples/WorkflowAgentTraceTest.java)、[文档入库](src/test/java/io/github/nondirectional/nonchain/examples/DocumentIngestionTest.java)与[带引用的回答](src/test/java/io/github/nondirectional/nonchain/examples/CitedAnswerTest.java)。直接运行应用请看[十个示例](../quickstarts/README.md)。

## 在本机运行

使用 JDK 21 和 Maven，在仓库根目录执行下列命令。第一条仅在进程内用 H2 运行 10 个验收方法。第二条需要本机 Docker，依次在临时 MySQL 和 PostgreSQL 实例上运行同一组测试及 [JDBC 契约](../../integrations/nonchain-jdbc/README.md#验证)。

```sh
mvn -B -f nonchain-parent/pom.xml -pl :integration-tests -am \
  '-Dtest=PersonalAgent*Test' -Dsurefire.failIfNoSpecifiedTests=false clean test
bash integrations/nonchain-jdbc/test-jdbc.sh
```

缓存和镜像齐全时可给两条命令加 `-o`。真实数据库脚本固定本机套接字，随机分配回环端口，只停止自己创建的容器。无需提供数据库账号或模型密钥。模型在进程内按测试输入回答，邮件工具只向测试列表写入记录。

## 核对旧数据和输出通道

在仓库根目录另行运行以下两个测试。它们只用合成输入和进程内存储。

```sh
mvn -pl :integration-tests -am -Dtest=LegacyDataMigrationTest,AgentOutputChannelsTest -Dsurefire.failIfNoSpecifiedTests=false clean test
```

[迁移用例](src/test/java/io/github/nondirectional/nonchain/examples/LegacyDataMigrationTest.java)覆盖旧消息可见性、来源和目标绑定、完整工具组、竞争写入和回执不明。实施前请看[旧数据处理](../../docs/migrations/upgrade-1.0.md#验证旧消息导入)。[输出通道用例](src/test/java/io/github/nondirectional/nonchain/examples/AgentOutputChannelsTest.java)逐一验证 `run`、`start`、正文和思考监听器的八种组合。

## 检查哪些结果

[测试宿主](src/test/java/io/github/nondirectional/nonchain/examples/PersonalHost.java)为每组场景生成独立租户，交叉运行同步和流式模型、关闭 Trace 和仅录制元数据四种配置。每次运行都核对事件的运行 ID、唯一终态、授权输出、累计用量和重开后的 Trace 可见范围。合成的敏感内容带 `secret-` 标记。模型上报用量和发送前的输入估算使用不同的计量，缺失实际报告时总用量保持未知。

| 场景 | 怎样触发 | 观察结果 |
| --- | --- | --- |
| [同名会话](src/test/java/io/github/nondirectional/nonchain/examples/PersonalAgentIsolationTest.java) | 两人共享定义、模型和运行时。四个父工具同时等待，另有两个后台任务竞争每个用户的一个执行位置 | 工具在等待前后读取相同资源。交换排队次序后，只有获准的子代理继承资料。第三个已认证用户单独接收输出。父子进度、会话和 Trace 按身份与实际 Agent 名隔离 |
| [长期偏好](src/test/java/io/github/nondirectional/nonchain/examples/PersonalAgentStorageTest.java) | 用户在新会话召回偏好。把同一个存储对象误交给同租户另一用户、其他租户的同名用户和另一个 Agent | 新会话只有偏好，没有原对话。错误绑定无法读取、改写或删除原值。重复创建返回版本冲突，原来源会话、运行 ID 和版本保持不变 |
| [连续压缩](src/test/java/io/github/nondirectional/nonchain/examples/PersonalAgentControlsTest.java) | 依次读取两份大报告，令第二次摘要成功、抛错或超出窗口 | 成功时保留最初的比较约束，原会话保存完整报告。失败时停止，超限请求未发送，每份报告只读一次 |
| [撤权与审批](src/test/java/io/github/nondirectional/nonchain/examples/PersonalAgentControlsTest.java) | 排队时撤权、读取者等待时撤权、重复提交批准，再对下一步同参数动作重用旧批准 | 排队者没有调用模型。已完成的私密草稿未交付。发送工具仅执行一次 |
| [回答后的版本冲突](src/test/java/io/github/nondirectional/nonchain/examples/PersonalAgentStorageTest.java) | 在最后一次模型完成事件中，由另一个连接提交交互 | 原运行仅以 `FAILED / SESSION_CONFLICT` 结束。竞争方历史和偏好写入回执均保留，没有重放工具 |

[偏好存储夹具](src/test/java/io/github/nondirectional/nonchain/examples/PreferenceSlot.java)只支持一个预先分配归属的 `drink` 键和一次获准的初始写入，拒绝删除。它用于验证宿主在工具授权之外仍检查归属和版本。生产应用需自行实现持久化偏好、同意管理与删除策略。[JDBC 模块](../../integrations/nonchain-jdbc/README.md)提供会话和 Trace 存储。测试驱动及这些夹具仅在测试类路径中使用。
