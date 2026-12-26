package com.non.chain.agent;

/**
 * 类型安全的运行上下文扩展键。
 *
 * <p>键的语义由实例身份决定，{@link #name()} 仅作诊断标识；不同实例即使同名也不冲突。
 * 本类不可变、不序列化，也不承载任何资源值。</p>
 *
 * @param <T> 绑定值的类型
 */
public final class RunContextKey<T> {

    private final String name;
    private final Class<T> type;

    private RunContextKey(String name, Class<T> type) {
        this.name = name;
        this.type = type;
    }

    public static <T> RunContextKey<T> of(String name, Class<T> type) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("RunContextKey name 不能为空");
        }
        if (type == null) {
            throw new IllegalArgumentException("RunContextKey type 不能为空: " + name);
        }
        return new RunContextKey<>(name, type);
    }

    public String name() {
        return name;
    }

    public Class<T> type() {
        return type;
    }

    @Override
    public String toString() {
        return "RunContextKey{" + name + "}";
    }
}
