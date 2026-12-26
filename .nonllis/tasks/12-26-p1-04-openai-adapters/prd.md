# P1-04 迁移 OpenAI 兼容、DashScope 和 vLLM 适配

Tier: large

## Goal

让同一个模型协议通过 OpenAI 兼容接口、DashScope 和 vLLM 发出多模态与工具请求，得到一致的同步和流式结果。

## Requirements

- 按 `docs/overview/refactor-1.0.md:20,132-149` 实现 `providers/nonchain-openai`。复用仓库已用的 SDK、角色转换和分片合并规则，支持模型与请求选项、文本和图片、工具 Schema、结构化输出格式声明、流式用量和停止原因。厂商差异留在适配器。
- 按 `docs/overview/module-boundaries-1.0.md:53-70` 迁移兼容的批量向量化和远程评分传输。`nonchain-model` 只补充无 SDK 的批量校验和计分协议。适配器只处理索引与分数，RAG 回配留给 P6-04。
- 覆盖 `docs/overview/test-migration-1.0.csv:247-252,257-259,261,414,418-419,421-425,427` 共 19 项。用本地回环服务验证请求、响应、错误、取消和工具配对。提供接入说明，验收后只勾选 P1-04。
- 排除真实付费调用、真实密钥、Java 类型到 Schema 的映射、Agent 及其回调与 Trace 联调、RAG 片段映射、旧代码清理和发布。

## Acceptance Criteria

- [x] 三类端点均通过本地 HTTP 与 SSE 验证。同一输入的文本、思考内容、工具调用、停止原因和用量一致；流中多次交错的工具分片按索引合并，后来的空名不能覆盖首个名称。
- [x] 图片字节、URL、系统消息、调用 ID、参数 Schema、输出上限与各厂商差异在实际请求中正确。准备后取消零发送，凭据及服务响应正文不出现在公开错误中。
- [x] 向量按输入顺序返回，拒绝缺项、重复、越界和维度异常。评分传输正确处理转义、可选 `top_n` 与缺失结果。宿主提供的客户端保持可用。
- [x] 旧行为清单、依赖图、独立模型应用、三套根构建、示例和差异检查全部通过。

## Plan

1. 35 分钟内实现角色转换、参数和错误边界，运行 `mvn -f nonchain-parent/pom.xml -pl :nonchain-openai -am clean test`。
2. 40 分钟内迁移同步、流式和分片累积，验证三类端点及异常流，运行适配器的本地 HTTP 和 SSE 测试。
3. 35 分钟内实现向量与评分协议，验证顺序、维度、错误及隔离，运行模型和适配器测试。
4. 35 分钟内补齐取消、客户端所有权、隐私、文档与迁移清单检查，运行 `clean verify`、`jdeps`、`javac`、三组根构建和 `git diff --check`，按独立评审意见复验。
