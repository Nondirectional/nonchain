package io.github.nondirectional.nonchain.agent;

import java.util.Optional;
import java.util.function.Supplier;

/** Host-supplied information for one tool invocation. Never part of the model's argument schema. */
public final class ToolContext extends RunContext {
    private final String idempotencyKey;
    private final PersonalAccess personal;

    ToolContext(Run run) {
        this(run, null, null);
    }

    /** Recheck a parent grant on a child worker. Keep the owner, observe the entire cancellation chain. */
    ToolContext(Run owner, Run worker) {
        super(owner, worker.workerCancellation, null, null);
        personal = null;
        idempotencyKey = null;
    }

    ToolContext(Run run, ToolEffect operation) {
        this(run, operation, null);
    }

    ToolContext(Run run, ToolEffect operation, PersonalAccess personal) {
        super(run, run.workerCancellation, personal == null ? null : personal::allowed,
                personal == null ? null : code -> personal.stop(new ToolResult.Denied(code)));
        this.personal = personal;
        idempotencyKey = operation == null ? null : operation.idempotencyKey();
    }

    /** Present only for a specific call of a tool declared with side effects. Pass it to the external service. */
    public Optional<String> idempotencyKey() {
        return Optional.ofNullable(idempotencyKey);
    }

    /**
     * Recheck the concrete tool call before changing personal data. Only the active effectful handler
     * has this permission. Stores must also enforce their own scope, version and operation policy.
     */
    public boolean canUpdatePersonalData() {
        return privateContext() && idempotencyKey != null && personal != null && personal.allowed();
    }

    /** One handler's personal data decisions. Writing also requires an operation key. */
    static final class PersonalAccess implements AutoCloseable {
        private volatile ToolResult stopped;
        private boolean closed;
        private volatile boolean requested;
        private volatile Supplier<ToolResult> check;

        PersonalAccess(Supplier<ToolResult> check) {
            this.check = check;
        }

        boolean requested() {
            return requested;
        }

        boolean allowed() {
            Supplier<ToolResult> current;
            synchronized (this) {
                current = check;
                if (current == null || stopped != null) {
                    return false;
                }
                requested = true;
            }
            var result = current.get();
            if (result != null) {
                stop(result);
            }
            return current == check && stopped == null;
        }

        // A transient refusal must survive later successful lookups and an ordinary handler return.
        private synchronized void stop(ToolResult result) {
            if (!closed && stopped == null) {
                stopped = result;
            }
        }

        ToolResult stopped() {
            return stopped;
        }

        // Never hold this lock across host code. A check returning after close cannot change the receipt.
        @Override public synchronized void close() {
            closed = true;
            check = null;
        }
    }

    @Override
    public String toString() {
        return "ToolContext[redacted]";
    }
}
