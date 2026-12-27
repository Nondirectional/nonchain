package io.github.nondirectional.nonchain.agent;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletionStage;

/** The worker, never a completion callback, owns the transition to execution. */
final class ToolApprovals {
    private static final ToolResult.Denied INVALID = new ToolResult.Denied(ToolResult.DenialCode.TOOL_AUTH_ERROR);
    static final ToolResult.Denied REFUSED = new ToolResult.Denied(ToolResult.DenialCode.TOOL_DENIED);

    private ToolApprovals() {}

    static boolean unchanged(Tool.Bound bound) {
        try {
            return same(bound.values(), bound.current().get());
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    // Map.equals ignores order, including when a route map is nested in a list.
    private static boolean same(Object expected, Object current) {
        if (expected instanceof Map<?, ?> a && current instanceof Map<?, ?> b) {
            var entries = b.entrySet().iterator();
            for (var field : a.entrySet()) {
                if (!entries.hasNext()) {
                    return false;
                }
                var other = entries.next();
                if (!field.getKey().equals(other.getKey()) || !same(field.getValue(), other.getValue())) {
                    return false;
                }
            }
            return !entries.hasNext();
        }
        if (expected instanceof List<?> a && current instanceof List<?> b) {
            var items = b.iterator();
            for (var item : a) {
                if (!items.hasNext() || !same(item, items.next())) {
                    return false;
                }
            }
            return !items.hasNext();
        }
        return Objects.equals(expected, current);
    }

    static ToolResult stopped(Run run) {
        var stopped = ToolDispatcher.stopped(run);
        return stopped == null && run.control.delegationRefused() ? REFUSED : stopped;
    }

    @SuppressWarnings("removal")
    static ToolResult await(Run run, ApprovalHandler handler, ApprovalRequest request) {
        if (handler == null) {
            return INVALID;
        }
        run.control.enterApproval();
        try {
            // Recover in the callback itself. Propagating a host error can invoke its diagnostic methods.
            // This callback may outlive the run, so it must not capture the run or the request.
            CompletionStage<?> channel = handler.request(request);
            var delivery = channel.handle((answer, error) ->
                    error == null && answer instanceof ApprovalDecision decision ? decision : null)
                    .toCompletableFuture();
            // A host stage may override blocking methods, and relaying its failure can read private text.
            // Keep the interruptible wait local. Only the dependent stage knows if scheduling succeeded.
            while (!delivery.isDone()) {
                var stopped = stopped(run);
                if (stopped != null) {
                    return stopped;
                }
                try {
                    Thread.sleep(20);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    run.control.cancel();
                    return new ToolResult.Cancelled();
                }
            }
            var stopped = stopped(run);
            if (stopped != null) {
                return stopped;
            }
            if (delivery.isCompletedExceptionally()) {
                return INVALID;
            }
            var decision = delivery.resultNow();
            if (decision == request.approve()) {
                return null;
            }
            return decision == request.reject() ? REFUSED : INVALID;
        } catch (VirtualMachineError | ThreadDeath fatal) {
            throw fatal;
        } catch (Throwable unavailable) {
            var stopped = stopped(run);
            return stopped == null ? INVALID : stopped;
        } finally {
            run.control.leaveApproval();
        }
    }
}
