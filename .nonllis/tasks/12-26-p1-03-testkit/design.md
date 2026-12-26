# 只依赖公开模型协议的 Testkit

`ScriptedChatModel` 继承 `AbstractChatModel`，在同一短临界区内记录分发并取出对应脚本步骤。离开临界区后再生成回复、发送片段或抛出脚本异常。同一脚本支持固定回复、定制片段、局部输出后中断以及函数式步骤。测试可查询实际分发的请求、序号和同步或流式模式。

`FakeTool` 绑定 `ToolSchema` 和本地处理器，检查调用名，按原 ID 生成工具结果消息。`EventRecorder` 只依赖 JDK，接收任意类型的事件，便于今后的 Agent 测试使用。测试辅助对象允许测试代码显式检查合成输入，默认断言只包含位置与计数。真实授权、参数校验和 Agent 工具调度属于 P3。

调用 `request.cancellation().throwIfCancelled()` 会在脚本模型的字节码中直接引用 core 的取消类型。为保持 P0-02 中的依赖方向，将这一步封装为 `ModelRequest.throwIfCancelled()`。该方法实时读取同一信号，不改变请求数据或取消时机。

沿用用户对路线图实施与 PRD 的持续授权。
