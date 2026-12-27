# 十个 Java 21 应用

在仓库根目录运行下列命令。`04` 可以换成表内任意两位编号。首次构建需要 Maven 依赖，缓存就绪后可在编号后加 `-o`。示例 01 仅需本机回环网络，使用临时端口和演示凭据。所有应用均可在没有外部模型服务、数据库或邮箱的环境中运行。

```sh
bash examples/quickstarts/run.sh 04
```

[逐项说明](../../docs/examples/target-api-1.0.md)列出宿主输入、预期结果和失败边界。每个入口都运行正常和失败路径。表中的依赖省略 `io.github.nondirectional:nonchain-` 前缀。

| 编号 | 场景 | Java 入口 | 直接依赖 | 可以观察到的结果 |
| --- | --- | --- | --- | --- |
| 01 | 最小模型调用 | [MinimalChat](openai/src/main/java/io/github/nondirectional/nonchain/examples/openai/MinimalChat.java) | [openai](openai/pom.xml) | 单次回答 `4`，拒绝凭据时返回 `AUTHENTICATION` |
| 02 | 流式多模态对话 | [ImageStream](model/src/main/java/io/github/nondirectional/nonchain/examples/model/ImageStream.java) | [model](model/pom.xml) | 两次增量组成“蓝色”，中断后只保留“蓝” |
| 03 | 强类型结构化输出 | [StructuredPerson](model/src/main/java/io/github/nondirectional/nonchain/examples/model/StructuredPerson.java) | [model](model/pom.xml) | 提取张三和年龄 28，区分语法错误与 `$.age` 校验错误 |
| 04 | 单 Agent 工具循环 | [WeatherLoop](agent/src/main/java/io/github/nondirectional/nonchain/examples/agent/WeatherLoop.java) | [agent](agent/pom.xml) | 两步查到杭州 22 ℃，连续调用达到步数上限 |
| 05 | 并行工具与 Skill | [ParallelBrief](agent/src/main/java/io/github/nondirectional/nonchain/examples/agent/ParallelBrief.java) | [agent](agent/pom.xml) | 路况先完成，按 `a、b、c、d` 回填，发信被拒绝 |
| 06 | 共享 Agent 的多用户会话 | [SharedAssistant](agent/src/main/java/io/github/nondirectional/nonchain/examples/agent/SharedAssistant.java) | [agent](agent/pom.xml) | 三个同名会话分别召回绿茶、咖啡、红茶，冲突不重放写入 |
| 07 | 大文件读取与上下文压缩 | [FileComparison](agent/src/main/java/io/github/nondirectional/nonchain/examples/agent/FileComparison.java) | [agent](agent/pom.xml) | 两次压缩后比较工期，摘要失败或超限时停止 |
| 08 | 子代理委派与审批 | [DraftApproval](agent/src/main/java/io/github/nondirectional/nonchain/examples/agent/DraftApproval.java) | [agent](agent/pom.xml) | 批准一次发信一次，拒绝、撤权和取消均不发信 |
| 09 | 类型安全工作流 | [IssueReview](workflow/src/main/java/io/github/nondirectional/nonchain/examples/workflow/IssueReview.java) | [workflow](workflow/pom.xml) | 分流为待修复或可发布，失败定位到 `check` 或 `hold` |
| 10 | 文档入库与 RAG 问答 | [Handbook](rag/src/main/java/io/github/nondirectional/nonchain/examples/rag/Handbook.java) | [document](rag/pom.xml)、[rag](rag/pom.xml) | 重复导入后回查 `handbook v1 #0`，空库得到 `NO_MATCH` |

## 验证整组示例

```sh
mvn -f nonchain-parent/pom.xml -pl :quickstart-openai,:quickstart-model,:quickstart-agent,:quickstart-workflow,:quickstart-rag -am verify
```

[父项目](pom.xml)导入 [BOM](../../nonchain-bom/pom.xml)，按五种最小依赖分别编译。测试调用与入口相同的应用代码，断言返回值、模型可见内容、调用次数和错误。每组的 Maven Enforcer 检查直接及传递引入的仓库模块。JUnit 仅用于测试，示例无需 Testkit，应用不参加库的安装或发布。

跨模块组合请看[工作流与 Agent 追踪测试](../integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/WorkflowAgentTraceTest.java)。应用在节点中捕获工作流运行 ID 和步号，按作用域取回父子记录，用工具所在步骤和位置连接子运行。[导出代码](../integration-tests/src/test/java/io/github/nondirectional/nonchain/examples/ApplicationTrace.java)只保留结构，避免将身份、消息或工具结果带入 JSON。

```sh
mvn -f nonchain-parent/pom.xml -pl :integration-tests -am -Dtest=WorkflowAgentTraceTest -Dsurefire.failIfNoSpecifiedTests=false test
```
