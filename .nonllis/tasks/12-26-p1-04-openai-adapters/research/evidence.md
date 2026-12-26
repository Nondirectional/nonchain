# P1-04 现状

- 基线 `0fd647e`。`chain/pom.xml:16-36` 使用 OpenAI Java 4.43.0 及 Jackson 2.22.1。`chain/src/main/java/com/non/chain/provider/AbstractOpenAILLM.java:252-303,430-456,506-552,645-673` 包含角色、两种响应和工具合并逻辑。`MessageNormalizer.java:23-93` 处理多系统消息与工具配对。
- 同目录 `DashscopeLLM.java:103-126` 显式发送思考开关及预算、top_k。`VLLM.java:111-141` 使用模板参数、单独预算字段、reasoning 返回字段与流式用量开关。
- `chain/src/main/java/com/non/chain/embedding/AbstractOpenAIEmbeddingModel.java:37-80` 依索引重排。`knowledge/OpenAICompatibleReranker.java:43-168` 组装评分请求，旧实现用手写字符串解析并可能把服务端响应暴露到异常。
- `chain/src/test/java/com/non/chain/provider/AbstractOpenAILLMAgentRequestTest.java:61-93` 使用仅监听 127.0.0.1 的 HTTP 服务。P1-04 清单中评分传输 10 项、角色归一化 7 项、取消和工具名称各 1 项。
