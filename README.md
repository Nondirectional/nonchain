# Nonchain 1.0.1

在 Java 21 应用里调用模型、运行带工具的 Agent、编排工作流，或从文档构建带引用的问答。按需引入 Maven 模块。对话接口、Agent 运行时与模型服务的 SDK 分开发布。

[安装](docs/overview/installation.md) · [1.0.1 本地发行与校验](docs/overview/release-1.0.md) · [首次对话](docs/overview/getting-started.md) · [十个可运行示例](examples/quickstarts/README.md) · [文档索引](docs/README.md) · [从 0.x 升级](docs/migrations/upgrade-1.0.md)

## 运行第一个示例

从仓库根目录使用 JDK 21、Maven 和 Bash。首轮构建需要下载依赖。示例中的模型和天气工具都在本机运行，无需密钥。

```sh
mvn -version
bash examples/quickstarts/run.sh 04
```

```text
COMPLETED 2 步 杭州现在 22 ℃
STEP_LIMIT_REACHED 4 步 正在查询
```

[天气助手](examples/quickstarts/agent/src/main/java/io/github/nondirectional/nonchain/examples/agent/WeatherLoop.java)先查天气，再根据工具回执回答。第二次故意让模型一直调用工具。应用要先检查 `RunResult.status()`，只有 `COMPLETED` 表示完成。即使最后一轮已有文字，达到步数上限也要保留停止原因。

## 选择依赖

从源码执行 `mvn clean install` 或使用[本地分发包](docs/overview/release-1.0.md#直接使用分发包)，再在应用中导入版本为 `1.0.1` 的 [nonchain-bom](nonchain-bom/pom.xml)。下表列出直接依赖，统一使用 `io.github.nondirectional`。完整 POM 见[安装说明](docs/overview/installation.md)。

| 要做的事 | 从这些模块开始 | 下一步 |
| --- | --- | --- |
| 使用宿主已有的模型 | `nonchain-model` | [模型协议与结构化输出](nonchain-model/README.md) |
| 连接 OpenAI 兼容服务 | `nonchain-openai` | [端点、能力和关闭连接](providers/nonchain-openai/README.md) |
| 让模型调工具、维护会话或委派 | `nonchain-agent` | [执行、权限与上下文](nonchain-agent/README.md) |
| 用业务状态和条件路由控制步骤 | `nonchain-workflow` | [评审分流](nonchain-workflow/README.md) |
| 解析、切分与检索文档 | `nonchain-document`、`nonchain-rag` | [带来源的回答](nonchain-rag/README.md#带来源的问答) |
| 在测试中重放模型响应 | `nonchain-testkit`，使用 `test` 范围 | [脚本模型](nonchain-testkit/README.md) |

按需增加 [Token 估算](integrations/nonchain-jtokkit/README.md)、[JDBC 存储](integrations/nonchain-jdbc/README.md)或 [Elasticsearch](integrations/nonchain-elasticsearch/README.md)。使用 JDBC 时由应用配置驱动与数据源。导入 BOM 本身不会把这些依赖带入运行时。

## 多用户应用

宿主认证租户、用户并核实资源权限。一份 `AgentSpec` 和一个 `AgentRuntime` 可以服务多个用户。每次调用创建独立的 `RunRequest`，会话按租户、用户、Agent、会话四项区分。工具执行前复核授权，写入冲突或提交结果不确定时要先核对回执，避免重复发送邮件等外部操作。

- [同名会话和独立偏好](docs/overview/personal-agent.md)说明如何划分存储范围。
- [综合验收](examples/integration-tests/README.md)演示并发、撤权、审批、预算与提交冲突。
- [迁移指南](docs/migrations/upgrade-1.0.md)列出破坏性变化、旧消息可见性核验和回退步骤。1.0 移除了 `com.non.chain` 旧入口。

## 构建与验证

```sh
mvn clean verify
python3 scripts/verify-modules.py
python3 scripts/test_verify_modules.py
```

构建覆盖 11 个库、纯模型应用、十个示例和应用级验收。Python 3 和 JDK 自带的 `jdeps` 用于[检查模块边界](docs/overview/module-boundaries-1.0.md#检查模块边界)。真实数据库和检索后端用独立的临时实例单独验证，见[测试入口](docs/examples/overview.md)。

[架构](docs/overview/architecture.md) · [路线图](docs/overview/refactor-1.0.md#todo-list) · [测试迁移清单](docs/overview/test-migration-1.0.md) · [变更日志](CHANGELOG.md) · [机器可读索引](llms.txt)

## 许可

MIT
