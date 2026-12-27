# 示例和测试入口

在本仓库根目录操作。先用 `mvn -version` 确认 Java 21。已缓存 Maven 依赖后，可以在示例编号后加 `-o`。示例都有明确的失败路径，用合成数据运行，不会向真实用户发信。

## 运行一个应用

```sh
bash examples/quickstarts/run.sh 08
```

这个示例先让子代理起草，再由宿主决定是否允许发信。批准后只发一次，拒绝、撤权和取消都不发信。直接查看[入口源码和测试](target-api-1.0.md#08-子代理委派与审批)。

| 选择编号 | 可以验证什么 |
| --- | --- |
| [01](target-api-1.0.md#01-最小模型调用)、[02](target-api-1.0.md#02-流式多模态对话)、[03](target-api-1.0.md#03-强类型结构化输出) | 兼容服务成功和认证失败、图文增量和中断、JSON 解析和字段校验 |
| [04](target-api-1.0.md#04-单-agent-工具循环)、[05](target-api-1.0.md#05-并行工具与-skill) | 工具回执、步数边界、并行完成顺序与访问拒绝 |
| [06](target-api-1.0.md#06-共享-agent-的多用户会话)、[07](target-api-1.0.md#07-大文件读取与上下文压缩)、[08](target-api-1.0.md#08-子代理委派与审批) | 同名会话、长期偏好、压缩和预算、委派和审批 |
| [09](target-api-1.0.md#09-类型安全工作流)、[10](target-api-1.0.md#10-文档入库与-rag-问答) | 业务分流、可定位的失败、带引用的回答和空结果 |

[应用目录](../../examples/quickstarts/README.md)将这十个入口分成五组最小依赖。想在自己的项目里复用时，复制相应的 Java 类和直接依赖，先按[安装说明](../overview/installation.md)导入 BOM。

## 验证整个应用

- `mvn clean verify` 会运行单元测试、五组示例测试和应用级测试。按[纯模型应用](../../examples/model-only/README.md#在仓库外使用)单独验证消费者能解析库版本。
- [多用户验收](../../examples/integration-tests/README.md)覆盖共享定义、工具、子任务、历史和遥测。另有[旧数据核验](../migrations/upgrade-1.0.md#验证旧消息导入)示例。
- 使用本机临时容器时，分别运行 [MySQL 与 PostgreSQL](../../integrations/nonchain-jdbc/README.md#验证) 和 [Elasticsearch](../../integrations/nonchain-elasticsearch/README.md#实例验证) 的脚本。默认的 Maven 构建不启动这些实例。
- [模块检查](../overview/module-boundaries-1.0.md#检查模块边界)还会核实公开 API、包名、字节码和依赖方向。
