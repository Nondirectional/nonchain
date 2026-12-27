# 接入依据

- `docs/overview/refactor-1.0.md:208-225`、`docs/overview/personal-agent.md:40-54,80-84` 和 `docs/examples/target-api-1.0.md:142-165` 规定原始交互可回放、用户目标与关键约束保留、资料从末尾裁剪、已完成结果成组、摘要请求本身受预算保护。草案中的软阈值为可选建议，第一版只在硬上限超出后启动。
- P4-05 的 RequestPlanner.java:40-63,104-149 在模型准备之后检查估算，在 ModelStarted 事件之后重新核实授权和模型声明。StepExecutor.java:20-54 只在预检通过后开始真实步骤。重新计量不能消耗工具脚本或伪造主模型请求。
- RunState.java:26-103 分开保存用户交互、临时提示、计量和用量。RunEngine.java:125-175 原本用已完成步数计算配额。摘要引入独立模型请求后必须计入配额和实际总用量，不能新增用户可见步骤。RunRecorder.java:119-162 从原始来源录制，压缩和摘要不应进入正文回调。
- RunSkills.java:45-76 的插入位置与本次交互数绑定。ContextAssembler.java:17-36 和 ModelContext.java:16-33 保留来源边界。保留本次消息数量与类别，确保历史前缀变化不影响转向和 Skill。Transcript.java:10-31 和模型 AbstractChatModel.java:43-65 已严格拒绝反序或缺失回执，窗口迁移不得绕开。
- `chain/src/test/java/com/non/chain/memory/MessageWindowChatMemoryTest.java` 和 `TokenWindowChatMemoryTest.java` 的 11 项旧断言要求计数窗口保留最近四条、系统指令计入上限、工具组不拆、反序与孤立结果剔除、Token 上限内原文不变。宿主旧记录仍可回放，调用窗口不会改写记录。

## 实现与验证入口

- ContextWindowTest 对应两套旧窗口测试。ProviderCompactionTest 另用真实编码器检查刚好保留最新问答以及少一个 Token 的差异，独立本地端点捕获两个模型的实际请求并覆盖服务错误、超限和私密性。
- ContextCompactionTest 验证相关性、精简、摘要顺序以及原始资料未丢失。短回执阈值与精简上限统一按 Unicode 码点计算。IncrementalSummaryTest 在同步、流式和 Trace 开关组合下验证 8100 → 4100、8400 → 7168，重复调用 ID 不混淆，第二次失败保留第一份摘要且不重试操作。
- CompactionGuardTest 和 CompactionIsolationTest 覆盖预算、授权、取消、私密请求、同名会话同时进入摘要器。验证均使用合成输入，未把生产资料发送到外部服务。

## 独立评审后的复验

- 初审发现，主模型读取能力期间，摘要接收方可能丢失私密能力或缩小窗口。SummaryHandoffTest 在准备、计量、发送前分别挂起主模型读取。调整配置或实时声明，同步与流式共 24 组均复现过期交付。主模型复核之后再读取摘要模型声明，最后仅查授权和取消。另在最后一次读取摘要声明时撤权，确保不会带出原始授权。
- 对图片保护的变异曾被摘要预算超限遮蔽。改为给摘要单独留出额度，检查计量次数及图片前后的实际正文。合成网址、内联图片与后续消息都不能交给摘要器。
