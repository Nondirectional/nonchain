package io.github.nondirectional.nonchain.agent;

import java.util.Objects;

/** An authenticated tenant and user, provided explicitly by the host. */
public final class RunIdentity {
    private final String tenantId;
    private final String userId;

    public RunIdentity(String tenantId, String userId) {
        this.tenantId = identifier(tenantId, "tenantId");
        this.userId = identifier(userId, "userId");
    }

    static String identifier(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
        return value;
    }

    public String tenantId() {
        return tenantId;
    }

    public String userId() {
        return userId;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof RunIdentity identity
                && tenantId.equals(identity.tenantId) && userId.equals(identity.userId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(tenantId, userId);
    }

    @Override
    public String toString() {
        return "RunIdentity[redacted]";
    }
}
