package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ToolArguments;
import io.github.nondirectional.nonchain.model.ToolOutput;
import io.github.nondirectional.nonchain.model.ToolParameters;
import io.github.nondirectional.nonchain.model.ToolSchema;

import java.lang.invoke.MethodType;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/** A shared tool definition. Only the runtime can supply the invocation context. */
public final class Tool<I extends Record, O> {
    @FunctionalInterface
    public interface Handler<I extends Record, O> {
        O execute(ToolContext context, I input) throws Exception;
    }

    private static final Set<String> IDENTITY_FIELDS = Set.of("tenantId", "userId", "agentId", "sessionId");

    private final ToolSchema schema;
    private final Class<I> inputType;
    private final ToolParameters<I> parameters;
    private final ToolTargets targets;
    private final boolean sideEffects;
    private final boolean approvalRequired;
    private final Class<?> outputType;
    private final Function<O, ToolResult> formatter;
    private final Set<String> ignoredFields;
    private final Handler<I, O> handler;

    private Tool(String name, String description, Class<I> input, Class<O> output, Handler<I, O> handler,
                 Function<O, ToolResult> formatter) {
        this.handler = Objects.requireNonNull(handler, "handler");
        inputType = input;
        parameters = ToolParameters.of(input);
        targets = null;
        sideEffects = false;
        approvalRequired = false;
        schema = new ToolSchema(name, description, parameters.schema());
        outputType = MethodType.methodType(output).wrap().returnType();
        this.formatter = formatter;
        var ignored = new HashSet<>(IDENTITY_FIELDS);
        for (var component : input.getRecordComponents()) {
            ignored.remove(component.getName());
        }
        ignoredFields = Set.copyOf(ignored);
    }

    public static <I extends Record, O> Tool<I, O> define(String name, String description, Class<I> input,
                                                        Class<O> output, Handler<I, O> handler) {
        var formatter = ToolOutput.of(output);
        return new Tool<>(name, description, input, output, handler,
                value -> new ToolResult.Success(formatter.format(value)));
    }

    /** Framework operations can preserve a store's explicit refusal. Business text remains a success. */
    static <I extends Record> Tool<I, ToolResult> operation(String name, String description, Class<I> input,
                                                          Handler<I, ToolResult> handler) {
        Objects.requireNonNull(handler, "handler");
        return new Tool<>(name, description, input, ToolResult.class, (context, arguments) -> {
            var result = handler.execute(context, arguments);
            // Capture the typed decision before recording the return or rechecking publication rights.
            if (result instanceof ToolResult.Denied denied) {
                context.denyPersonalAccess(denied.code());
            }
            return result;
        }, Function.identity());
    }

    private Tool(Tool<I, O> source, ToolTargets targets, boolean sideEffects, boolean approvalRequired) {
        this.targets = targets;
        this.sideEffects = sideEffects;
        this.approvalRequired = approvalRequired;
        schema = targets == source.targets ? source.schema : targets.restrict(source.schema, targets.names());
        inputType = source.inputType;
        parameters = source.parameters;
        outputType = source.outputType;
        formatter = source.formatter;
        ignoredFields = source.ignoredFields;
        handler = source.handler;
    }

    /** Restrict a required string parameter. The runtime authorizes each candidate separately. */
    public Tool<I, O> targets(String field, String... names) {
        if (targets != null) {
            throw new IllegalStateException("This tool already has a target field");
        }
        return new Tool<>(this, ToolTargets.of(inputType, field, names), sideEffects, approvalRequired);
    }

    /** Declare that invoking this handler may modify external state. Does not grant permission. */
    public Tool<I, O> withSideEffects() {
        return sideEffects ? this : new Tool<>(this, targets, true, approvalRequired);
    }

    public boolean hasSideEffects() {
        return sideEffects;
    }

    /** Require an independent host decision in addition to authorization. Side effects are declared separately. */
    public Tool<I, O> requiringApproval() {
        return approvalRequired ? this : new Tool<>(this, targets, sideEffects, true);
    }

    public boolean requiresApproval() {
        return approvalRequired;
    }

    ToolTargets targets() {
        return targets;
    }

    public ToolSchema schema() {
        return schema;
    }

    O invoke(ToolContext context, String json) throws Exception {
        Objects.requireNonNull(context, "context").cancellation().throwIfCancelled();
        if (approvalRequired) {
            throw new IllegalStateException("Approval requires an active run");
        }
        var input = parameters.parse(json);
        context.cancellation().throwIfCancelled();
        return checked(handler.execute(context, input));
    }

    ToolArguments arguments(String json) {
        return ToolArguments.parse(json).without(ignoredFields);
    }

    Bound bind(ToolArguments arguments) {
        var input = parameters.bind(arguments);
        Supplier<Map<String, Object>> project = approvalRequired
                ? () -> parameters.exactValues(input) : () -> parameters.values(input);
        return new Bound(project.get(), project, context -> {
            O output = handler.execute(context, input);
            // Record the return before calling user accessors, validating or encoding the output.
            return () -> formatter.apply(checked(output));
        });
    }

    @FunctionalInterface
    interface Invocation {
        Supplier<ToolResult> call(ToolContext context) throws Exception;
    }

    record Bound(Map<String, Object> values, Supplier<Map<String, Object>> current, Invocation action) {
        @Override
        public String toString() {
            return "Bound[redacted]";
        }
    }

    private O checked(O output) {
        if (!outputType.isInstance(output)) {
            throw new IllegalArgumentException("Invalid tool result");
        }
        return output;
    }

    static Tool<?, ?> annotated(Object target, Method method) {
        var definition = method.getAnnotation(ToolDef.class);
        var args = method.getParameterTypes();
        if (!Modifier.isPublic(method.getModifiers()) || Modifier.isStatic(method.getModifiers())
                || method.getTypeParameters().length != 0 || args.length < 1 || args.length > 2
                || !method.trySetAccessible()) {
            throw invalidSignature();
        }
        boolean contextFirst = args[0] == ToolContext.class;
        int data = contextFirst ? 1 : 0;
        if (data >= args.length || !args[data].isRecord()
                || args.length == 2 && args[1 - data] != ToolContext.class) {
            throw invalidSignature();
        }
        return bind(target, method, definition, args[data].asSubclass(Record.class),
                method.getReturnType(), contextFirst);
    }

    private static <I extends Record, O> Tool<I, O> bind(Object target, Method method, ToolDef definition,
                                                       Class<I> input, Class<O> output, boolean contextFirst) {
        var tool = define(definition.name(), definition.description(), input, output, (context, value) -> {
            Object[] args = method.getParameterCount() == 1 ? new Object[]{value}
                    : contextFirst ? new Object[]{context, value} : new Object[]{value, context};
            try {
                // A primitive return is boxed by reflection. The common invocation path checks the boxed type.
                @SuppressWarnings("unchecked")
                O result = (O) method.invoke(target, args);
                return result;
            } catch (InvocationTargetException failed) {
                if (failed.getCause() instanceof Exception exception) {
                    throw exception;
                }
                if (failed.getCause() instanceof Error error) {
                    throw error;
                }
                throw new IllegalStateException("Tool invocation failed");
            }
        });
        if (definition.approvalRequired()) {
            tool = tool.requiringApproval();
        }
        if (definition.sideEffects()) {
            tool = tool.withSideEffects();
        }
        return definition.targetField().isEmpty() && definition.targets().length == 0 ? tool
                : tool.targets(definition.targetField(), definition.targets());
    }

    private static IllegalArgumentException invalidSignature() {
        return new IllegalArgumentException("A tool requires one input record and an optional host context");
    }

    @Override
    public String toString() {
        return "Tool[redacted]";
    }
}
