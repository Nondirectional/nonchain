# DashScope 兼容请求

在 [OpenAI 兼容适配器](openai-compatible-llm.md)的构建器上选择 `.dialect(OpenAIDialect.DASHSCOPE)`。模型名、端点、凭据和能力由部署配置提供。升级旧的 `DashscopeLLM` 时需要改成统一的 `OpenAICompatibleModel`。

| 构建器设置 | 适配器发出的字段 | 限制 |
| --- | --- | --- |
| `.thinking(false)` | `enable_thinking: false` | DashScope 模式显式发送关闭标记 |
| `.thinking(true).thinkingBudget(128)` | `enable_thinking` 和 `thinking_budget` | 预算必须为正，且已打开思考 |
| `.topK(20)` | `top_k` | 仅 DashScope 模式接受正值 |

`thinkingBudget` 是服务的思考选项。Agent 在每一轮组装消息、计量工具定义和预留输出的规则见[上下文预算](../../nonchain-agent/README.md#每轮检查上下文预算)。两处需要分别设置。

适配器从 `reasoning_content` 读取思考内容，文本增量与思考增量分别交付。保持默认不展示思考内容，按宿主授权提供专用接收器。可从[请求测试](../../providers/nonchain-openai/src/test/java/io/github/nondirectional/nonchain/openai/ProviderRequestTest.java)查看普通与流式请求的实际字段。测试只验证本库的转换，部署支持范围由宿主核实。
