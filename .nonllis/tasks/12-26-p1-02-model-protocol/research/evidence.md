# P1-02 依据

基线 `c238e33`。`chain/src/main/java/com/non/chain/provider/AbstractOpenAILLM.java:41-109` 在共享对象上保存可写温度、输出上限和多系统消息开关。`chain/src/main/java/com/non/chain/provider/LLM.java:14-42` 允许切换开关。在 1.0 中由构造时的能力声明取代。

`chain/src/test/java/com/non/chain/ChatChunkTest.java:10-102` 包含多工具、空分片与组合分片。`MessageTest.java:34-55` 涵盖多模态和工具消息。`provider/AbstractOpenAILLMFilterTest.java:147-152` 的能力设置改用只读配置。已有独立消费应用验证 `model → core`，本项不新增运行时库。
