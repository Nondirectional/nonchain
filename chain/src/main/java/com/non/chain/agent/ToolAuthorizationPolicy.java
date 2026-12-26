package com.non.chain.agent;

import java.util.Objects;

/**
 * 工具授权策略，必须 Pure/幂等：不产生 I/O、不写日志、不修改可见状态，
 * 结果仅由请求与上下文决定。框架在每轮发现与各执行边界重新调用，不缓存跨轮 allow。
 */
@FunctionalInterface
public interface ToolAuthorizationPolicy {

    ToolAuthorizationDecision check(ToolAuthorizationRequest request);

    static ToolAuthorizationPolicy allowAll() {
        return request -> ToolAuthorizationDecision.allow();
    }

    static ToolAuthorizationPolicy denyAll() {
        return request -> ToolAuthorizationDecision.deny(null, null);
    }

    /** 组合两个策略，任一拒绝即拒绝（短路），只收缩不扩大权限。 */
    static ToolAuthorizationPolicy allOf(ToolAuthorizationPolicy first, ToolAuthorizationPolicy second) {
        Objects.requireNonNull(first, "first 不能为空");
        Objects.requireNonNull(second, "second 不能为空");
        return request -> {
            ToolAuthorizationDecision d1 = first.check(request);
            if (!d1.allowed()) {
                return d1;
            }
            return second.check(request);
        };
    }
}
