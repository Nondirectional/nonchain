package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Application-scoped entry point. User-specific data belongs to a single run. */
public final class AgentRuntime implements AutoCloseable {
    private final RunEngine engine;
    private final Telemetry telemetry;
    private final ContextProvider contextProvider;
    private final ContextCompactor compactor;
    private final TokenBudget budget;
    private final BackgroundQueue.Limits background;
    private final Executor executor;
    private final Semaphore asyncSlots;
    private volatile boolean closed;

    private AgentRuntime(Builder builder) {
        var tools = new ToolExecutor(builder.authorization, builder.onToolAttempt, builder.before, builder.after,
                builder.maxParallelTools, builder.effectRecorder, builder.approvalHandler);
        engine = new RunEngine(tools, builder.diagnostics, builder.sessions, builder.tokenBudget);
        telemetry = builder.telemetry;
        contextProvider = builder.contextProvider;
        compactor = builder.compactor;
        budget = builder.tokenBudget;
        background = new BackgroundQueue.Limits(builder.maxParallelChildren, builder.backgroundWaitNanos);
        executor = builder.executor;
        asyncSlots = new Semaphore(builder.maxConcurrentAsyncRuns);
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Run synchronously on the caller's thread. */
    public RunResult run(AgentSpec spec, RunRequest request) {
        requireOpen();
        return engine.execute(createRun(spec, request, null));
    }

    /**
     * Bind progress before scheduling. A queued run counts toward the asynchronous limit.
     * @throws IllegalStateException if this runtime is closed
     * @throws RejectedExecutionException if the limit is reached or the executor rejects submission
     */
    public RunHandle start(AgentSpec spec, RunRequest request, Consumer<RunEvent> listener) {
        Objects.requireNonNull(listener, "listener");
        requireOpen();
        var run = createRun(spec, request, asyncSlots::release);
        if (listener != request.events()) {
            run.control.events.subscribe(listener);
        }
        var handle = new RunHandle(run.control);
        if (!asyncSlots.tryAcquire()) {
            throw new RejectedExecutionException("Asynchronous run limit reached");
        }
        try {
            requireOpen();
            executor.execute(() -> executeAsync(run));
            return handle;
        } catch (RuntimeException | Error failure) {
            // An inline executor may have already completed the run on this thread.
            if (run.control.status() == RunStatus.PENDING) {
                asyncSlots.release();
            }
            throw failure;
        }
    }

    @SuppressWarnings("removal")
    private void executeAsync(Run run) {
        try {
            engine.execute(run);
        } catch (VirtualMachineError | ThreadDeath fatal) {
            run.onWorkerFailure();
            throw fatal;
        } catch (Throwable failure) {
            // A borrowed pool can intercept failures before an uncaught-exception handler sees them.
            run.onWorkerFailure();
        }
    }

    private void requireOpen() {
        if (closed) {
            throw new IllegalStateException("Agent runtime is closed");
        }
    }

    /** Stop admission. Already accepted work continues. All shared resources remain with the host. */
    @Override
    public void close() {
        closed = true;
    }

    private Run createRun(AgentSpec spec, RunRequest request, Runnable releaseSlot) {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(request, "request");
        return new Run(spec, request, Session.empty(SessionKey.of(spec, request)), telemetry, releaseSlot,
                contextProvider, compactor, budget, null, background);
    }

    public static final class Builder {
        private BiConsumer<RunId, RuntimeException> diagnostics = (id, failure) -> {};
        private SessionStore sessions;
        private ContextProvider contextProvider;
        private TokenBudget tokenBudget;
        private ContextCompactor compactor;
        private ToolEffectRecorder effectRecorder = (owner, effect) -> {};
        private Telemetry telemetry = Telemetry.off();
        private Executor executor = command -> Thread.ofVirtual().inheritInheritableThreadLocals(false).start(command);
        private int maxConcurrentAsyncRuns = 128;
        private int maxParallelTools = 1;
        private int maxParallelChildren = BackgroundQueue.DEFAULTS.parallelism();
        private long backgroundWaitNanos = BackgroundQueue.DEFAULTS.waitNanos();
        private ApprovalHandler approvalHandler;
        private ToolAuthorization authorization = access -> false;
        private Consumer<ToolAccess> onToolAttempt = access -> {};
        private final List<Predicate<ToolAccess>> before = new ArrayList<>();
        private final List<BiFunction<ToolAccess, ToolResult.Executed, ToolResult.Executed>> after = new ArrayList<>();

        private Builder() {}

        /**
         * Borrow a host executor. It must execute each accepted command once or reject by throwing.
         * The default starts an independent virtual thread per run.
         */
        public Builder executor(Executor value) {
            executor = Objects.requireNonNull(value, "executor");
            return this;
        }

        /** Limit running and queued asynchronous work. Default 128. Synchronous calls use the caller's thread. */
        public Builder maxConcurrentAsyncRuns(int value) {
            if (value < 1) {
                throw new IllegalArgumentException("Asynchronous run limit must be positive");
            }
            maxConcurrentAsyncRuns = value;
            return this;
        }

        /**
         * Limit concurrent actions per tool group. Default 1 runs in model order on the run's thread.
         * Parallel actions use independent virtual threads and require thread-safe handlers and callbacks.
         */
        public Builder maxParallelTools(int value) {
            if (value < 1) {
                throw new IllegalArgumentException("Tool concurrency limit must be positive");
            }
            maxParallelTools = value;
            return this;
        }

        /** Limit background children per parent, independently of tool and async run limits. Default 1. */
        public Builder maxParallelChildren(int value) {
            if (value < 1) {
                throw new IllegalArgumentException("Child concurrency limit must be positive");
            }
            maxParallelChildren = value;
            return this;
        }

        /**
         * Bound each explicit wait and the parent's entire collection batch. Default 60 seconds.
         * After a batch timeout, the parent still waits for cooperative worker shutdown.
         */
        public Builder backgroundWaitTimeout(Duration value) {
            if (!Objects.requireNonNull(value, "background wait timeout").isPositive()) {
                throw new IllegalArgumentException("Background wait timeout must be positive");
            }
            try {
                backgroundWaitNanos = value.toNanos();
            } catch (ArithmeticException overflow) {
                throw new IllegalArgumentException("Background wait timeout exceeds nanosecond range", overflow);
            }
            return this;
        }

        /** Authorize each candidate and each concrete call. The default denies all tools. */
        public Builder authorization(ToolAuthorization policy) {
            authorization = Objects.requireNonNull(policy, "authorization");
            return this;
        }

        /** Provide the host channel for marked tools, including delegated calls. Missing channels deny. */
        public Builder approvalHandler(ApprovalHandler handler) {
            approvalHandler = Objects.requireNonNull(handler, "approval handler");
            return this;
        }

        /** Trusted pre-execution callback. Permission and cancellation are checked again on return. */
        public Builder onToolAttempt(Consumer<ToolAccess> listener) {
            onToolAttempt = Objects.requireNonNull(listener, "tool attempt listener");
            return this;
        }

        /** Append a trusted guard for authorized, validated calls. Returning false stops the chain and denies. */
        public Builder beforeToolCall(Predicate<ToolAccess> interceptor) {
            before.add(Objects.requireNonNull(interceptor, "before tool call"));
            return this;
        }

        /**
         * Append a transformation of a handler's success or safe failure. Never receives a denial or cancellation.
         * The returned content is intended for the model. Interceptors must support concurrent calls.
         */
        public Builder afterToolCall(BiFunction<ToolAccess, ToolResult.Executed, ToolResult.Executed> interceptor) {
            after.add(Objects.requireNonNull(interceptor, "after tool call"));
            return this;
        }

        /** Persist external operation progress in the host. The run result always retains local outcomes. */
        public Builder toolEffectRecorder(ToolEffectRecorder recorder) {
            effectRecorder = Objects.requireNonNull(recorder, "tool effect recorder");
            return this;
        }

        /** Borrow a host-owned store for the authenticated session. The default has no shared history. */
        public Builder sessionStore(SessionStore value) {
            sessions = Objects.requireNonNull(value, "session store");
            return this;
        }

        /** Load one private snapshot per run. This disables content recording and raw diagnostics. */
        public Builder contextProvider(ContextProvider provider) {
            contextProvider = Objects.requireNonNull(provider, "context provider");
            return this;
        }

        /** Check the exact input and cap the output of each request, including tool follow-ups. */
        public Builder tokenBudget(TokenBudget budget) {
            tokenBudget = Objects.requireNonNull(budget, "budget");
            return this;
        }

        /** Compress only over-budget working copies. All runs on this runtime become private. */
        public Builder contextCompactor(ContextCompactor value) {
            compactor = Objects.requireNonNull(value, "context compactor");
            return this;
        }

        public Builder telemetry(Telemetry value) {
            telemetry = Objects.requireNonNull(value, "telemetry");
            return this;
        }

        /** Trusted host diagnostics. Exceptions may contain sensitive data. Disabled on private runs. */
        public Builder diagnostics(BiConsumer<RunId, RuntimeException> listener) {
            diagnostics = Objects.requireNonNull(listener, "diagnostics");
            return this;
        }

        public AgentRuntime build() {
            if (compactor != null && tokenBudget == null) {
                throw new IllegalStateException("Context compaction requires a token budget");
            }
            return new AgentRuntime(this);
        }
    }
}
