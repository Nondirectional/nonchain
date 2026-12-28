package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.StopReason;
import io.github.nondirectional.nonchain.model.ToolCall;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;

/** Collect one tree and publish only the completed, sanitized snapshot. */
final class RunRecorder {
    private static final long ROOT = 1;

    private final RunId id;
    private final SessionKey owner;
    private final TraceStore store;
    private final TracePolicy policy;
    private final AtomicLong sequence = new AtomicLong(ROOT);
    private final ConcurrentLinkedQueue<Span> closed = new ConcurrentLinkedQueue<>();
    private volatile boolean discardContent;
    private long startedAt;
    private long start;

    RunRecorder(RunId id, SessionKey owner, Telemetry telemetry, boolean allowContent) {
        this.id = id;
        this.owner = owner;
        store = telemetry.store;
        policy = allowContent ? telemetry.policy : null;
    }

    TraceScope enter() {
        startedAt = System.currentTimeMillis();
        start = System.nanoTime();
        return resumeRoot();
    }

    /** Rebind the existing root on a fallback path without resetting the run's timing. */
    TraceScope resumeRoot() {
        return bind(ROOT);
    }

    private TraceScope bind(long number) {
        return new TraceScope(store == null ? null : new TraceContext(id, number));
    }

    Span compaction(int step) {
        return new Span(ROOT, TraceSpan.Kind.COMPACTION, step, 0);
    }

    Span model(int step) {
        return new Span(ROOT, TraceSpan.Kind.MODEL, step, 0);
    }

    Span tool(long modelId, int step, int position) {
        return new Span(modelId, TraceSpan.Kind.TOOL, step, position);
    }

    void finish(RunResult result, ChildLink origin) {
        if (store == null) {
            return;
        }
        Observers.deliver(() -> {
            var spans = new ArrayList<TraceSpan>();
            var root = new HashMap<String, Object>();
            root.put("steps", result.steps().size());
            if (origin != null) {
                root.put("parentRunId", origin.parentRunId().toString());
                root.put("parentStep", origin.step());
                root.put("parentPosition", origin.position());
                root.put("background", origin.background());
            }
            spans.add(new TraceSpan(ROOT, 0, TraceSpan.Kind.RUN, 0, 0, TraceSpan.outcome(result.status()),
                    startedAt, System.nanoTime() - start, root));
            var links = new HashMap<Long, ChildLink>();
            for (var child : result.children()) {
                var link = child.link();
                links.put(ToolAction.index(link.step(), link.position()), link);
            }
            closed.stream().sorted(Comparator.comparingLong(span -> span.id))
                    .map(span -> span.snapshot(links.get(ToolAction.index(span.step, span.position))))
                    .forEach(spans::add);
            store.save(owner, new RunTrace(id, result.status(), result.steps().size(), result.contextWindow(),
                    result.usage(), result.failure(), spans));
        });
    }

    @SuppressWarnings("removal")
    private String redact(TracePolicy.Field field, String value) {
        if (policy == null || discardContent) {
            return null;
        }
        try {
            var safe = policy.redact(owner, field, value);
            if (safe != null && safe.length() > TraceValues.MAX_STRING_LENGTH) {
                discardContent = true;
                return null;
            }
            return safe;
        } catch (VirtualMachineError | ThreadDeath fatal) {
            throw fatal;
        } catch (Throwable failure) {
            discardContent = true;
            return null;
        }
    }

    final class Span implements AutoCloseable {
        final long id = sequence.incrementAndGet();
        private final long parent;
        private final TraceSpan.Kind kind;
        private final int step;
        private final int position;
        private final Map<String, Object> metadata = new HashMap<>();
        private final Map<String, Object> content = new HashMap<>();
        private final long startedAt = System.currentTimeMillis();
        private final long start = System.nanoTime();
        private final TraceScope scope = bind(id);
        private TraceSpan.Outcome outcome = TraceSpan.Outcome.ERROR;
        private long elapsed = -1;

        private Span(long parent, TraceSpan.Kind kind, int step, int position) {
            this.parent = parent;
            this.kind = kind;
            this.step = step;
            this.position = position;
        }

        void cancelled() {
            outcome = TraceSpan.Outcome.CANCELLED;
        }

        void compaction(long before, RunEvent.CompactionFinished done) {
            outcome = switch (done.outcome()) {
                case APPLIED -> TraceSpan.Outcome.OK;
                case EXHAUSTED -> TraceSpan.Outcome.STOPPED;
                case CANCELLED -> TraceSpan.Outcome.CANCELLED;
                case SUMMARY_FAILED, ERROR -> TraceSpan.Outcome.ERROR;
            };
            metadata.put("outcome", done.outcome().name());
            metadata.put("passes", done.passes());
            metadata.put("beforeTokens", before);
            metadata.put("afterTokens", done.inputTokens());
            metadata.put("summaryCalled", done.summaryCalled());
            done.summaryUsage().ifPresent(usage -> {
                metadata.put("summaryInputTokens", usage.inputTokens());
                metadata.put("summaryOutputTokens", usage.outputTokens());
            });
        }

        void modelResponse(RunState state, int preparedMessageCount, ModelResponse response, boolean streaming) {
            if (store == null) {
                return;
            }
            var reason = response.stopReason();
            outcome = reason == StopReason.STOP || reason == StopReason.TOOL_CALLS
                    ? TraceSpan.Outcome.OK : TraceSpan.Outcome.ERROR;
            metadata.put("streaming", streaming);
            metadata.put("stopReason", reason.name());
            metadata.put("messageCount", preparedMessageCount);
            metadata.put("toolCalls", response.toolCalls().size());
            response.usage().ifPresent(usage -> {
                metadata.put("inputTokens", usage.inputTokens());
                metadata.put("outputTokens", usage.outputTokens());
            });
            if (policy == null || discardContent) {
                return;
            }
            var messages = new ArrayList<Map<String, String>>();
            // A provider may merge roles or add text. Only original messages have a trusted field of origin.
            for (var message : state.recordable()) {
                // Tool content belongs to its authorized action. Never reclassify it as a prompt field.
                var field = switch (message.role()) {
                    case SYSTEM -> TracePolicy.Field.SYSTEM;
                    case USER -> TracePolicy.Field.USER;
                    case ASSISTANT -> TracePolicy.Field.ANSWER;
                    case TOOL -> null;
                };
                if (field == null) {
                    continue;
                }
                var value = redact(field, message.text());
                if (value != null) {
                    messages.add(Map.of("role", message.role().name(), "content", value));
                }
            }
            if (!messages.isEmpty()) {
                content.put("messages", messages);
            }
            put("answer", TracePolicy.Field.ANSWER, response.text());
        }

        void toolResult(ToolCall call, ToolResult result) {
            outcome = switch (result) {
                case ToolResult.Success ignored -> TraceSpan.Outcome.OK;
                case ToolResult.Denied ignored -> TraceSpan.Outcome.DENIED;
                case ToolResult.Failed ignored -> TraceSpan.Outcome.ERROR;
                case ToolResult.Cancelled ignored -> TraceSpan.Outcome.CANCELLED;
            };
            if (policy != null && !discardContent && result instanceof ToolResult.Success success) {
                put("name", TracePolicy.Field.TOOL_NAME, call.name());
                put("arguments", TracePolicy.Field.TOOL_ARGUMENTS, call.arguments());
                put("result", TracePolicy.Field.TOOL_RESULT, success.content());
            }
        }

        private void put(String key, TracePolicy.Field field, String raw) {
            var safe = redact(field, raw);
            if (safe != null) {
                content.put(key, safe);
            }
        }

        private TraceSpan snapshot(ChildLink child) {
            var attributes = new HashMap<>(metadata);
            if (child != null) {
                attributes.put("childRunId", child.runId().toString());
                attributes.put("background", child.background());
            }
            if (!discardContent) {
                attributes.putAll(content);
            }
            return new TraceSpan(id, parent, kind, step, position, outcome, startedAt, elapsed, attributes);
        }

        @Override
        public void close() {
            if (elapsed >= 0) {
                return;
            }
            scope.close();
            elapsed = System.nanoTime() - start;
            if (store != null) {
                closed.add(this);
            }
        }
    }
}
