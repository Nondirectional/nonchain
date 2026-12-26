package com.non.chain.agent;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 宿主显式传入的不可变运行上下文。
 *
 * <p>承载可信身份、类型安全的运行资源键与工具授权策略。身份只能由宿主从认证结果构造，
 * 框架不从模型参数、消息或 ThreadLocal 推断/覆盖它。本类不序列化、不输出身份值与句柄值，
 * 不进入工具 schema、模型消息、Trace、异常或日志。</p>
 *
 * <p>未显式配置策略时默认 {@link ToolAuthorizationPolicy#denyAll()}（fail-closed）；
 * 旧版无上下文入口保持原有行为不变。</p>
 */
public final class AgentRunContext {

    private final RunIdentity identity;
    private final ToolAuthorizationPolicy policy;
    private final Map<RunContextKey<?>, Object> resources;

    private AgentRunContext(Builder builder) {
        this.identity = Objects.requireNonNull(builder.identity, "RunIdentity 不能为空");
        this.policy = builder.policy != null ? builder.policy : ToolAuthorizationPolicy.denyAll();
        this.resources = Collections.unmodifiableMap(new LinkedHashMap<>(builder.resources));
    }

    public RunIdentity identity() {
        return identity;
    }

    public ToolAuthorizationPolicy policy() {
        return policy;
    }

    public <T> Optional<T> get(RunContextKey<T> key) {
        Objects.requireNonNull(key, "key 不能为空");
        return Optional.ofNullable(key.type().cast(resources.get(key)));
    }

    public <T> T require(RunContextKey<T> key) {
        return get(key).orElseThrow(() -> new IllegalStateException("运行上下文缺少资源: " + key.name()));
    }

    /**
     * 派生子代理上下文：身份与资源不变，策略与父策略按 AND 组合（只能更严）。
     */
    public AgentRunContext narrow(ToolAuthorizationPolicy childPolicy) {
        Objects.requireNonNull(childPolicy, "childPolicy 不能为空");
        Builder builder = new Builder()
                .identity(identity)
                .policy(ToolAuthorizationPolicy.allOf(policy, childPolicy));
        builder.resources.putAll(resources);
        return builder.build();
    }

    @Override
    public String toString() {
        return "AgentRunContext{redacted}";
    }

    /** 宿主认证后的运行身份值对象；不序列化、不输出字段值。 */
    public static final class RunIdentity {

        private final String tenantId;
        private final String userId;
        private final String agentId;
        private final String sessionId;

        private RunIdentity(Builder builder) {
            this.tenantId = builder.tenantId;
            this.userId = builder.userId;
            this.agentId = builder.agentId;
            this.sessionId = builder.sessionId;
        }

        public String tenantId() {
            return tenantId;
        }

        public String userId() {
            return userId;
        }

        public String agentId() {
            return agentId;
        }

        public String sessionId() {
            return sessionId;
        }

        @Override
        public String toString() {
            return "RunIdentity{tenantId=" + present(tenantId)
                    + ", userId=" + present(userId)
                    + ", agentId=" + present(agentId)
                    + ", sessionId=" + present(sessionId) + "}";
        }

        private static String present(String value) {
            return value == null ? "absent" : "set";
        }

        public static Builder builder() {
            return new Builder();
        }

        public static final class Builder {
            private String tenantId;
            private String userId;
            private String agentId;
            private String sessionId;

            private Builder() {}

            /** 单租户应用可省略。 */
            public Builder tenantId(String tenantId) {
                this.tenantId = normalize(tenantId, "tenantId");
                return this;
            }

            /** 必填：可信用户标识。 */
            public Builder userId(String userId) {
                this.userId = normalize(userId, "userId");
                return this;
            }

            /** 单 Agent 应用可省略。 */
            public Builder agentId(String agentId) {
                this.agentId = normalize(agentId, "agentId");
                return this;
            }

            /** 必填：可信会话归属标识。 */
            public Builder sessionId(String sessionId) {
                this.sessionId = normalize(sessionId, "sessionId");
                return this;
            }

            public RunIdentity build() {
                if (userId == null) {
                    throw new IllegalArgumentException("RunIdentity.userId 不能为空");
                }
                if (sessionId == null) {
                    throw new IllegalArgumentException("RunIdentity.sessionId 不能为空");
                }
                return new RunIdentity(this);
            }

            private static String normalize(String value, String field) {
                return value == null || value.isBlank() ? null : value;
            }
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {

        private RunIdentity identity;
        private ToolAuthorizationPolicy policy;
        private final Map<RunContextKey<?>, Object> resources = new LinkedHashMap<>();

        private Builder() {}

        public Builder identity(RunIdentity identity) {
            this.identity = Objects.requireNonNull(identity, "RunIdentity 不能为空");
            return this;
        }

        /** 未设置时默认 denyAll；显式设置 allowAll 表示宿主有意不限制工具。 */
        public Builder policy(ToolAuthorizationPolicy policy) {
            this.policy = policy;
            return this;
        }

        public <T> Builder put(RunContextKey<T> key, T value) {
            Objects.requireNonNull(key, "key 不能为空");
            Objects.requireNonNull(value, "资源值不能为空: " + key.name());
            if (!key.type().isInstance(value)) {
                throw new IllegalArgumentException("资源值类型不匹配: " + key.name());
            }
            resources.put(key, value);
            return this;
        }

        public AgentRunContext build() {
            return new AgentRunContext(this);
        }
    }
}
