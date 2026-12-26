package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ToolParameters;
import io.github.nondirectional.nonchain.model.ToolSchema;

import java.lang.invoke.MethodType;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Objects;
import java.util.Set;

/** A shared tool definition. Only the runtime can supply the invocation context. */
public final class Tool<I extends Record, O> {
    @FunctionalInterface
    public interface Handler<I extends Record, O> {
        O execute(ToolContext context, I input) throws Exception;
    }

    private static final Set<Class<?>> SCALARS = Set.of(String.class, Boolean.class, Byte.class, Short.class,
            Integer.class, Long.class, Float.class, Double.class, BigInteger.class, BigDecimal.class);

    private final ToolSchema schema;
    private final ToolParameters<I> parameters;
    private final Class<?> outputType;
    private final Handler<I, O> handler;

    private Tool(String name, String description, Class<I> input, Class<O> output, Handler<I, O> handler) {
        this.handler = Objects.requireNonNull(handler, "handler");
        parameters = ToolParameters.of(input);
        schema = new ToolSchema(name, description, parameters.schema());
        outputType = MethodType.methodType(output).wrap().returnType();
        if (outputType.isRecord()) {
            ToolParameters.of(outputType.asSubclass(Record.class));
        } else if (!SCALARS.contains(outputType) && !outputType.isEnum()) {
            throw new IllegalArgumentException("Unsupported tool result type");
        }
    }

    public static <I extends Record, O> Tool<I, O> define(String name, String description, Class<I> input,
                                                        Class<O> output, Handler<I, O> handler) {
        return new Tool<>(name, description, input, output, handler);
    }

    public ToolSchema schema() {
        return schema;
    }

    O invoke(ToolContext context, String json) throws Exception {
        Objects.requireNonNull(context, "context").cancellation().throwIfCancelled();
        var input = parameters.parse(json);
        context.cancellation().throwIfCancelled();
        var output = handler.execute(context, input);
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
        return define(definition.name(), definition.description(), input, output, (context, value) -> {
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
    }

    private static IllegalArgumentException invalidSignature() {
        return new IllegalArgumentException("A tool requires one input record and an optional host context");
    }

    @Override
    public String toString() {
        return "Tool[redacted]";
    }
}
