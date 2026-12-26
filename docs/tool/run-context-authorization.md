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
  - 普通运行和仅启用预算的运行中，`RecordingCallback` 仍会记录模型消息与工具结果。启用动态 provider 的 scoped 运行使用下文的仅元数据观测边界。
  - 工具 handler 自身返回的资源值、凭据或写的日志不在框架保护范围内：handler 应只返回授权后的业务结果或固定非敏感文本。

## 动态上下文与逐请求 Token 预算

宿主可以为 scoped 运行提供一份动态快照，再按实际使用的模型设置输出预留。下面的 Java 11 示例接收已认证的运行上下文、配置了正数上下文窗口的模型，以及宿主按身份加载的参考资料。

```java
import com.non.chain.ChatResult;
import com.non.chain.Message;
import com.non.chain.agent.Agent;
import com.non.chain.agent.AgentRunContext;
import com.non.chain.agent.ContextSnapshot;
import com.non.chain.agent.TokenBudget;
import com.non.chain.provider.LLM;
import com.non.chain.tool.ToolRegistry;
import java.util.List;
import java.util.function.Function;

public class DynamicContextExample {

    public static ChatResult run(LLM model, ToolRegistry tools, AgentRunContext authenticatedRun,
                                 Function<AgentRunContext, List<String>> loadOwnedReferences) {
        Agent agent = Agent.builder(model, tools)
                .contextProvider(run -> ContextSnapshot.of(
                        "使用平台配置的工具规则，按用户的语言回答。",
                        loadOwnedReferences.apply(run)))
                .tokenBudget(TokenBudget.of(512))
                .build();

        return agent.runWithContext(authenticatedRun,
                List.of(Message.user("请整理与本次会话相关的资料。")));
    }
}
```

- 每次 scoped 顶层运行只加载一次快照。受控的 platform 指令进入 system，用户可编辑资料进入独立的 user 消息，内容为 JSON 字符串数组。角色分层有助于模型区分指令和资料，工具权限始终由宿主授权策略及框架执行门禁决定。
- 快照只进入各轮模型请求。String 入口使用宿主已绑定的会话记忆，List 入口由宿主加载和保存隔离后的历史。模型或工具在正常业务结果中复述资料时，结果仍按原有对话规则处理。
- 前后台子代理继承预算和仅元数据观测模式，并按自己的模型窗口检查。子代理运行只发现和执行本层普通工具与 Skill。宿主通过注册项 `.inheritContextSnapshot(true)` 显式许可子代理接收原始快照。委派任务和对话片段可能含父模型复述的资料，宿主应据此选择子代理模型和范围。框架在调用工具 handler 前检查后台取消状态，内置适配器也在提交给 SDK 前检查。已提交的请求和已开始的工具沿用既有执行边界。
- 预算独立于动态上下文生效。每轮按授权后的工具定义、归一化的可见消息和协议开销估算输入。内置适配器将输出上限设为既有上限与预留中的较小值，未知窗口、估算失败与超限会在发出该请求前失败。默认 cl100k_base 文本估算会因模型和模板而异，图片或自定义请求形状可通过 `TokenBudget.of(512, estimator)` 接入宿主估算器。
- 配置动态 provider 的 scoped 运行只在 Agent 事件中发布轮次、脱敏完成事件或固定失败码。流式入口仍使用流式模型传输，完整结果由方法返回。框架 Trace 保留运行元数据，Agent 与内置模型适配器的内容回调在该运行内关闭。仅启用预算的运行仍会发布内容事件。
- 内置 OpenAI 兼容适配器支持这两项能力。自定义模型及内置适配器的自定义子类须显式通过 `LLM.supportsAgentRequestOptions()` 接入，遵守 `executeAgentRequest(...)` 的请求级输出限制和私有观测契约。扩展附加的输入也须纳入估算，发送前须调用 `AgentRequestOptions.checkActive()`。缺少高级请求支持的模型在启用能力前仍可通过原入口使用。
