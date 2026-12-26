# 运行上下文与工具权限

`AgentRunContext` 用于把**平台认证后得到的可信身份**和运行资源显式传给一次 Agent 运行，并在工具发现与每次实际执行时授权。它是框架扩展点，不替代平台的登录认证、数据库行级隔离或检索过滤。

## 最小用法（Java 11 可编译）

```java
import com.non.chain.ChatResult;
import com.non.chain.agent.Agent;
import com.non.chain.agent.AgentRunContext;
import com.non.chain.agent.RunContextKey;
import com.non.chain.agent.ToolAuthorizationDecision;
import com.non.chain.agent.ToolAuthorizationPolicy;
import com.non.chain.provider.LLM;
import com.non.chain.tool.ToolRegistry;

public class RunContextExample {

    // 类型安全的资源句柄键：宿主自定义对象，不会进入工具 schema、模型消息或 Trace
    public static final class Workspace {
        private final String root; // 仅宿主内部持有；不提供可回传模型的访问器
        public Workspace(String root) {
            this.root = root;
        }
    }

    public static final RunContextKey<Workspace> WORKSPACE =
            RunContextKey.of("workspace", Workspace.class);

    public static AgentRunContext buildContext(String tenantId, String userId,
                                               String agentId, String sessionId) {
        // 1. identity 只能来自宿主认证结果，不能从模型工具参数读取 userId/tenantId。
        //    userId 与 sessionId 必填；tenantId（单租户可省）与 agentId 可选。
        AgentRunContext.RunIdentity identity = AgentRunContext.RunIdentity.builder()
                .tenantId(tenantId)
                .userId(userId)
                .agentId(agentId)
                .sessionId(sessionId)
                .build();

        // 2. 策略必须 Pure/幂等（无 I/O、不写日志、不改状态），并采用默认拒绝白名单。
        //    discovery 与 execution 共用同一 check；targetName 是具体子代理目标名。
        ToolAuthorizationPolicy policy = request -> {
            // 仅显式允许无子代理目标的普通工具 list_files
            if ("list_files".equals(request.toolName()) && request.targetName() == null) {
                return ToolAuthorizationDecision.allow();
            }
            // 仅显式允许委派给白名单子代理 research-agent（不信任模型 enum）
            if ("delegate_to_subagent".equals(request.toolName())
                    && "research-agent".equals(request.targetName())) {
                return ToolAuthorizationDecision.allow();
            }
            // 其余工具/代理目标（含控制工具与未知目标）一律默认拒绝；
            // 自定义 code/message 只是私有诊断，框架只输出固定公开码与安全提示。
            return ToolAuthorizationDecision.deny("INTERNAL", "private detail");
        };

        return AgentRunContext.builder()
                .identity(identity)
                .policy(policy) // 未设置时同样默认 denyAll()（fail-closed）
                .put(WORKSPACE, new Workspace("/tenant/" + tenantId + "/ws"))
                .build();
    }

    public static void runAgent(LLM llm, AgentRunContext context) {
        ToolRegistry tools = new ToolRegistry();
        tools.register("list_files", "列出工作区文件").handle(args -> {
            // 工具内通过 ToolArgs.runContext() 读取宿主上下文，而不是读参数里的 tenant_id。
            // 只校验句柄已绑定并返回固定非敏感结果；不要把 Workspace.root()、句柄、凭据等
            // 资源值返回给模型、写入事件/Span 或日志。
            args.runContext().require(WORKSPACE);
            return "工作区访问已授权（文件清单由受控界面展示）";
        });

        Agent agent = Agent.builder(llm, tools).build();
        // scoped 入口：context 为 null 会 fail-fast；拒绝只返回固定公开码与安全提示。
        ChatResult result = agent.runWithContext(context, "查看我的文件");
        System.out.println(result.content());

        // 旧入口保持原有行为（不启用上下文授权）：
        // agent.run("旧调用");
        // 不要用无上下文入口处理需要权限隔离的用户请求。
    }
}
```

## 行为契约与注意事项

- **默认拒绝白名单**：未显式设置 `policy` 的 `AgentRunContext` 默认 `ToolAuthorizationPolicy.denyAll()`；策略应按工具名、具体 `targetName` 与必要参数显式放行，其余拒绝。
- **发现与执行双重授权**：每轮模型请求的工具列表先按 `ToolAuthorizationPolicy` 过滤（含普通工具、DIRECT/DELEGATE 具体子代理目标、控制工具、Skill），并记录本轮允许目标快照。每次执行再与快照求交，并按真实参数调用 `request.discovery() == false` 的检查。
  - 模型幻觉调用发现阶段被拒的工具名会得到固定 `TOOL_NOT_AVAILABLE` 拒绝，不能被执行阶段策略偶然放行。
  - DELEGATE 模式下 `request.toolName()` 为 `delegate_to_subagent`、`request.targetName()` 为具体子代理名；控制工具 `get_subagent_result`/`steer_subagent` 也会按具体代理目标逐个做发现授权与执行授权。
  - 隐式 join/等待投递同样按原委派工具名、原调用 ID 与原始参数重新授权。
- **拒绝与动态撤销**：
  - 拒绝只返回固定公开码（`TOOL_DENIED` 等 5 个）与固定安全提示，并发出 `AgentEvent.ToolDenied`。宿主在 `ToolAuthorizationDecision.deny(code, message)` 里填写的自定义文案只是私有诊断，框架不会透传给模型或 Trace。
  - 策略抛出异常同样 fail-closed（`TOOL_AUTH_ERROR`）。运行过程中撤销权限：尚未执行的调用、排队后尚未启动的后台子代理（子代理 LLM/工具都不会运行）、等待中的 `get_subagent_result(wait=true)` 结果读取及隐式 join 投递，都会重新检查策略并拒绝结果输出。
- **子代理与并行传播**：前台和后台 SubAgent 自动继承 `AgentRunContext`（身份与资源不变，策略为父 AND 子，子代理还可配置 `.authorizationPolicy(...)` 进一步缩权）。并行工具与后台 worker 也会关联父 `traceId`。
- **legacy 与多用户边界**：
  - 旧 `run(...)`、`ToolRegistry.execute(name, args)` 不启用新授权，保持原行为。不要让无上下文入口处理需要权限隔离的用户请求。
  - **不要跨用户共享有状态 `ChatMemory`**。`ChatMemoryStore` 只接收 `conversationId` 字符串，框架不会自动把 `RunIdentity.tenantId/userId` 映射进存储键；平台必须为不同租户/用户/会话映射唯一存储键，或在每个请求内为该用户构建独立的 Memory。
  - 既有 `RecordingCallback` 仍会记录模型消息与工具结果；在后续 Trace 脱敏策略就绪前，涉及真实私人资料时请关闭 `.trace(...)` 录制。
  - 工具 handler 自身返回的资源值、凭据或写的日志不在框架保护范围内：handler 应只返回授权后的业务结果或固定非敏感文本。
