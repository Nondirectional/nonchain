# P1-03 调研

基线 `b7f5125`。`chain/src/test/java/com/non/chain/agent/FakeRunLlm.java:19-49,87-108` 提供预设回复、消息与工具捕获和流式工具输出。`AdvancedFakeLlm.java:16-50,80-105` 支持自定义函数、请求参数和流式分支。`TestText.java` 中的 Agent 事件访问暂留在上层测试。

`nonchain-testkit/pom.xml:12-21` 只依赖模型层。`nonchain-model/src/main/java/io/github/nondirectional/nonchain/model/AbstractChatModel.java:25-89` 已统一能力、配对和取消检查。模型进入分发前被拒绝时不能消耗脚本。

首次构建后，`jdeps -verbose:class` 在 `ScriptedChatModel` 和其 Builder 中查到了直接引用的 `CancellationToken`。按用户授权完善请求门禁，同时验收 Maven 声明与实际字节码。
