# Nonchain 1.0 文档

第一次使用可以从[安装](overview/installation.md)和[第一次对话](overview/getting-started.md)开始。想看完整的应用代码，直接运行[十个示例](../examples/quickstarts/README.md)。已有 0.x 项目请先读[升级与旧数据处理](migrations/upgrade-1.0.md)。

## 按任务查找

| 我想做什么 | 阅读顺序 | 可以直接运行的代码 |
| --- | --- | --- |
| 选择依赖与理解生命周期 | [简介](overview/introduction.md) · [架构](overview/architecture.md) · [依赖图](overview/module-boundaries-1.0.md) | [纯模型应用](../examples/model-only/README.md) |
| 发送请求，处理模型响应 | [消息和增量](llm/message.md) · [多模态输入](llm/multimodal.md) · [结构化输出](llm/structured-output.md) | [模型示例 01–03](examples/target-api-1.0.md#01-最小模型调用) |
| 连接模型服务 | [兼容端点](llm/openai-compatible-llm.md) · [DashScope](llm/dashscope-llm.md) · [vLLM](llm/vllm.md) · [向量模型](embedding/model.md) | [回环服务](../examples/quickstarts/openai/src/main/java/io/github/nondirectional/nonchain/examples/openai/MinimalChat.java) |
| 设置工具和权限 | [显式定义](tool/fluent-api.md) · [注解](tool/annotation.md) · [目录与冲突](tool/tool-registry.md) · [授权](tool/run-context-authorization.md) | [工具、并行与 Skill](examples/target-api-1.0.md#04-单-agent-工具循环) |
| 共享 Agent，隔离身份与会话 | [Personal Agent](overview/personal-agent.md) · [运行时](../nonchain-agent/README.md) · [预算估算](../integrations/nonchain-jtokkit/README.md) · [JDBC](../integrations/nonchain-jdbc/README.md) | [多用户验收](../examples/integration-tests/README.md) |
| 让应用决定下一步 | [类型安全工作流](graph/workflow.md) | [评审分流](examples/target-api-1.0.md#09-类型安全工作流) |
| 从原文生成可定位的片段 | [文档模型](document/model.md) · [解析与 OCR](document/readers.md) · [清洗](document/cleaners.md) · [切分](document/splitters.md) | [样本文档](../nonchain-document/src/test/java/io/github/nondirectional/nonchain/document/DocumentSamplesTest.java) |
| 检索并返回引用 | [版本化索引](knowledge/store.md) · [范围与过滤](knowledge/metadata-filter.md) · [重排和问答](../nonchain-rag/README.md) | [员工手册问答](examples/target-api-1.0.md#10-文档入库与-rag-问答) |
| 使用 Elasticsearch | [接入](elasticsearch/store.md) · [BM25](elasticsearch/bm25.md) · [混合检索](elasticsearch/hybrid-retrieval.md) · [旧索引迁移](migrations/elasticsearch-only.md) | [真实实例验证](../integrations/nonchain-elasticsearch/README.md#实例验证) |

## 验证与升级

- [1.0.0 本地发行说明](overview/release-1.0.md)提供分发包校验、独立消费和从源码重建的步骤。
- [示例和测试入口](examples/overview.md)说明本机运行、隔离消费和真实存储验证各覆盖什么。
- [脚本化测试](../nonchain-testkit/README.md)展示如何使用合成输入和有序响应验证模型调用。
- [重构路线图](overview/refactor-1.0.md)保留验收条件。[迁移清单](overview/test-migration-1.0.md)可从旧测试方法定位新套件。
- [变更日志](../CHANGELOG.md)记录各版本的变化。旧版入口请按[升级指南](migrations/upgrade-1.0.md)回查。
