package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelCapabilities;
import io.github.nondirectional.nonchain.model.ModelConfig;
import io.github.nondirectional.nonchain.model.ModelRequest;

import java.util.List;
import java.util.Objects;

/** Prepare the exact model input. The planner holds no cross-request permissions or measurements. */
final class RequestPlanner {
    private final ToolDispatcher tools;
    private final TokenBudget budget;

    RequestPlanner(ToolDispatcher tools, TokenBudget budget) {
        this.tools = tools;
        this.budget = budget;
    }

    /** Observe the common window without validating the reservation or initiating a request. */
    void observeWindow(Run run) {
        var model = run.spec.model();
        var published = model.capabilities();
        run.state.contextWindow(budget == null ? published.contextWindow()
                : TokenBudget.contextWindow(model.config().capabilities(), published));
    }

    /** Reject an unsuitable model before accessing the host's private data source. */
    void checkContextSupport(Run run) {
        var limits = readLimits(run);
        limits.require(ModelCapabilities.Feature.PRIVATE_CONTEXT);
        if (run.request.streaming()) {
            limits.require(ModelCapabilities.Feature.STREAMING);
        }
    }

    record Prepared(ModelRequest input, Limits limits) {}

    record Measurement(Prepared prepared, TokenEstimate estimate) {}

    /** Without a token budget, keep the existing preparation and event order. */
    Prepared preflight(Run run, ModelRequest original) {
        if (budget == null) {
            return null;
        }
        original.throwIfCancelled();
        run.skills.retainAuthorized(run, original);
        var initial = measure(run, original, run.selection);
        if (initial.estimate.fits()) {
            return initial.prepared;
        }
        if (run.compactor == null) {
            throw new TokenBudget.Stop();
        }
        var compression = new ContextCompression(run, initial);
        var accepted = compression.reduce(budget, selection -> measure(run, original, selection),
                new PrimaryChecks(run, initial.prepared));
        // Validate the exact candidate again after CompactionFinished, before publishing ModelStarted.
        validateCurrent(run, accepted);
        return accepted;
    }

    /** A summary handoff needs the original authorization even after checking the other model. */
    final class PrimaryChecks {
        private final Run run;
        private final Prepared primary;

        private PrimaryChecks(Run run, Prepared primary) {
            this.run = run;
            this.primary = primary;
        }

        void validate() {
            validateCurrent(run, primary);
        }

        void authorize() {
            checkAccess(run, primary.input);
        }
    }

    private Measurement measure(Run run, ModelRequest original, ContextSelection selection) {
        var prepared = prepare(run, original, selection);
        var estimate = budget.measure(run.state.completedSteps() + 1, prepared.limits.window,
                run.spec.model(), prepared.limits.config, prepared.input, run.request.streaming());
        validateCurrent(run, prepared);
        run.state.measured(estimate);
        return new Measurement(prepared, estimate);
    }

    ModelRequest forDispatch(Run run, ModelRequest original, Prepared measured) {
        if (measured == null) {
            original.throwIfCancelled();
            run.skills.retainAuthorized(run, original);
            return prepare(run, original, ContextSelection.FULL).input;
        }
        // ModelStarted listeners can change authorization or the model after estimation.
        validateCurrent(run, measured);
        return measured.input;
    }

    private void validateCurrent(Run run, Prepared prepared) {
        prepared.input.throwIfCancelled();
        checkAccess(run, prepared.input);
        requireCurrent(run, prepared.limits);
        confirmAccess(run, prepared.input, prepared.limits);
        prepared.input.throwIfCancelled();
    }

    /** Recheck the model after a policy lookup, then authorize the handoff under the final declarations. */
    private Limits confirmAccess(Run run, ModelRequest input, Limits limits) {
        boolean measuredTools = mustCheckTools(run, input);
        if (!measuredTools && !run.skills.hasInstructions() && run.origin == null && run.children == null) {
            return limits;
        }
        checkAccess(run, input);
        input.throwIfCancelled();
        // Model callbacks can block too. Never carry an earlier permission across this read.
        var current = readLimits(run);
        if (budget != null && !current.equals(limits)) {
            throw new TokenBudget.Stop(RunFailure.MODEL_INPUT_UNMEASURABLE);
        }
        checkAccess(run, input);
        return current;
    }

    private void requireCurrent(Run run, Limits limits) {
        if (!limits.equals(readLimits(run))) {
            throw new TokenBudget.Stop(RunFailure.MODEL_INPUT_UNMEASURABLE);
        }
    }

    private boolean mustCheckTools(Run run, ModelRequest input) {
        return (budget != null || run.origin != null || run.children != null) && !input.tools().isEmpty();
    }

    private void checkAccess(Run run, ModelRequest input) {
        if (mustCheckTools(run, input) && !tools.discover(run).schemas().containsAll(input.tools())) {
            throw new IllegalStateException("Tool access changed during model preparation");
        }
        run.skills.checkAccess(run);
        run.requireDelegation();
    }

    /** Both the initial request and the adapter's normalized input must fit the advertised capabilities. */
    private Prepared prepare(Run run, ModelRequest original, ContextSelection selection) {
        original.throwIfCancelled();
        var before = confirmAccess(run, original, readLimits(run));
        boolean streaming = run.request.streaming();
        var feature = ModelCapabilities.Feature.MULTIPLE_SYSTEM_MESSAGES;
        boolean multiple = before.config.capabilities().supports(feature) && before.published.supports(feature);
        var context = ContextAssembler.assemble(run, original, multiple, selection);
        var builder = original.toBuilder().messages(context.messages());
        if (budget != null) {
            builder.maxOutputTokens(before.window.maxOutputTokens());
        }
        var request = builder.build();
        var resolved = before.resolve(request, streaming);
        resolved.throwIfCancelled();
        var prepared = run.spec.model().prepare(resolved);
        request.throwIfCancelled();
        if (prepared.privateContext() != request.privateContext()
                || prepared.cancellation() != request.cancellation()
                || !prepared.tools().equals(request.tools())
                || !Objects.equals(prepared.outputSchema(), request.outputSchema())
                || !actions(prepared).equals(actions(request))) {
            throw new IllegalStateException("Model preparation changed the request scope");
        }
        if (run.contextProvider != null || run.compactor != null || run.origin != null || run.children != null) {
            context.checkPrivateInput(prepared.messages());
        }
        if (budget != null && !Objects.equals(request.maxOutputTokens(), prepared.maxOutputTokens())) {
            throw new TokenBudget.Stop(RunFailure.MODEL_INPUT_UNMEASURABLE);
        }
        // Either host callback can block while the other permission changes, in either direction.
        checkAccess(run, prepared);
        var after = confirmAccess(run, prepared, readLimits(run));
        if (!after.equals(before)) {
            if (budget != null) {
                throw new TokenBudget.Stop(RunFailure.MODEL_INPUT_UNMEASURABLE);
            }
            after.resolve(request, streaming);
        }
        // A single Skill after a tool group also requires support for non-leading system messages.
        if ((multiple && run.skills.hasSystemInstruction()) || multipleSystems(request) || multipleSystems(prepared)) {
            after.require(feature);
        }
        var checked = after.resolve(prepared, streaming);
        return new Prepared(checked, after);
    }

    private static boolean multipleSystems(ModelRequest request) {
        return request.messages().stream().filter(m -> m.role() == Message.Role.SYSTEM).limit(2).count() == 2;
    }

    private Limits readLimits(Run run) {
        var model = run.spec.model();
        var config = model.config();
        var published = model.capabilities();
        var available = budget == null ? published.contextWindow()
                : TokenBudget.contextWindow(config.capabilities(), published);
        run.state.contextWindow(available);
        return new Limits(config, published, budget == null ? null : budget.window(config, published, available));
    }

    record Limits(ModelConfig config, ModelCapabilities published, TokenBudget.Window window) {
        static Limits of(ModelConfig config, ModelCapabilities published, TokenBudget budget) {
            var available = TokenBudget.contextWindow(config.capabilities(), published);
            return new Limits(config, published, budget.window(config, published, available));
        }

        void require(ModelCapabilities.Feature feature) {
            config.capabilities().require(feature);
            published.require(feature);
        }

        ModelRequest resolve(ModelRequest request, boolean streaming) {
            if (streaming) {
                require(ModelCapabilities.Feature.STREAMING);
            }
            var resolved = request.resolve(config);
            return published.equals(config.capabilities()) ? resolved
                    : resolved.resolve(new ModelConfig(config.model(), published));
        }
    }

    private static List<Message> actions(ModelRequest request) {
        var messages = request.messages();
        Transcript.checkToolGroups(messages);
        return messages.stream().filter(m -> m.role() == Message.Role.TOOL || !m.toolCalls().isEmpty()).toList();
    }
}
