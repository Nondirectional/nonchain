package com.non.chain.flow;

import com.non.chain.Message;

import java.lang.reflect.Array;
import java.util.*;

public class State {

    private final Map<String, Object> data;
    private final List<Message> history;

    public State() {
        this.data = new HashMap<>();
        this.history = new ArrayList<>();
    }

    /**
     * 复制数据中的 List、Set、Map 的值和数组，保留同一快照内的共享引用。
     * 容器的具体实现可能改变。Map 键、Message 及其他业务对象按引用保留。
     */
    public State(State other) {
        this.data = other.snapshotData();
        this.history = new ArrayList<>(other.history);
    }

    private Map<String, Object> snapshotData() {
        Map<String, Object> snapshot = new HashMap<>();
        Snapshot snapshotter = new Snapshot();
        data.forEach((key, value) -> snapshot.put(key, snapshotter.copyValue(value)));
        return snapshot;
    }

    private static final class Snapshot {
        private final IdentityHashMap<Object, Object> copies = new IdentityHashMap<>(4);
        private final IdentityHashMap<Object, Class<?>> components = new IdentityHashMap<>(2);

        private Object copyValue(Object value) {
            if (value == null) {
                return null;
            }
            Object existing = copies.get(value);
            if (existing != null) {
                return existing;
            }
            // 先登记空容器，再访问其内容，避免循环引用导致无限递归。
            if (value instanceof Map) {
                Map<Object, Object> copy = new LinkedHashMap<>();
                copies.put(value, copy);
                ((Map<?, ?>) value).forEach((k, v) -> copy.put(k, copyValue(v)));
                return copy;
            }
            if (value instanceof List || value instanceof Set) {
                Collection<?> source = (Collection<?>) value;
                Collection<Object> copy;
                if (source instanceof Set) {
                    copy = new LinkedHashSet<>();
                } else if (source instanceof LinkedList) {
                    // LinkedList 也可作为 Queue[] 或 Deque[] 的元素。
                    copy = new LinkedList<>();
                } else {
                    copy = new ArrayList<>(source.size());
                }
                copies.put(value, copy);
                for (Object item : source) {
                    copy.add(copyValue(item));
                }
                return copy;
            }
            if (value.getClass().isArray()) {
                int length = Array.getLength(value);
                Class<?> component = value.getClass().getComponentType();
                Object copy = Array.newInstance(snapshotComponent(value), length);
                copies.put(value, copy);
                if (component.isPrimitive()) {
                    System.arraycopy(value, 0, copy, 0, length);
                } else {
                    for (int i = 0; i < length; i++) {
                        ((Object[]) copy)[i] = copyValue(((Object[]) value)[i]);
                    }
                }
                return copy;
            }
            return value;
        }

        // 先选定数组类型再登记副本，避免事后替换数组破坏共享引用和环。
        private Class<?> snapshotComponent(Object array) {
            Class<?> type = array.getClass().getComponentType();
            if (type.isPrimitive() || type.isAssignableFrom(Object[].class)) {
                return type;
            }
            // 共享子数组只预判一次。递归遇到当前数组时，先使用可容纳子数组的宽类型。
            Class<?> known = components.get(array);
            if (known != null) {
                return known;
            }
            if (type.isArray()) {
                components.put(array, Object[].class);
            }
            Class<?> result = compatibleComponent((Object[]) array, type);
            components.put(array, result);
            return result;
        }

        private Class<?> compatibleComponent(Object[] array, Class<?> type) {
            if (type.isArray()) {
                for (Object row : array) {
                    if (!(row instanceof Object[])) {
                        continue;
                    }
                    Class<?> inner = snapshotComponent(row);
                    if (!type.getComponentType().isAssignableFrom(inner)) {
                        return Object[].class;
                    }
                }
                return type;
            }
            for (Object item : array) {
                if (item == null) {
                    continue;
                }
                Class<?> target;
                if (item instanceof Map) {
                    target = LinkedHashMap.class;
                } else if (item instanceof Set) {
                    target = LinkedHashSet.class;
                } else if (item instanceof List) {
                    target = item instanceof LinkedList ? LinkedList.class : ArrayList.class;
                } else {
                    continue;
                }
                if (!type.isAssignableFrom(target)) {
                    // Vector[] 可放宽成 List[]，Dictionary[] 中的 Properties 则需放宽成 Object[]。
                    if (List.class.isAssignableFrom(type)) return List.class;
                    if (Set.class.isAssignableFrom(type)) return Set.class;
                    if (Map.class.isAssignableFrom(type)) return Map.class;
                    return Object.class;
                }
            }
            return type;
        }
    }

    public State put(String key, Object value) {
        data.put(key, value);
        return this;
    }

    @SuppressWarnings("unchecked")
    public <T> Optional<T> get(String key) {
        return Optional.ofNullable((T) data.get(key));
    }

    @SuppressWarnings("unchecked")
    public <T> T getOrDefault(String key, T defaultValue) {
        return (T) data.getOrDefault(key, defaultValue);
    }

    public boolean has(String key) {
        return data.containsKey(key);
    }

    /**
     * 返回外层只读的快照，供 trace 采集 state_in/state_out。
     * 嵌套容器的复制范围同 {@link #State(State)}。
     */
    public Map<String, Object> data() {
        return Collections.unmodifiableMap(snapshotData());
    }

    public State addMessage(Message message) {
        history.add(message);
        return this;
    }

    public List<Message> history() {
        return Collections.unmodifiableList(new ArrayList<>(history));
    }

    public Optional<String> lastAssistantMessage() {
        for (int i = history.size() - 1; i >= 0; i--) {
            Message msg = history.get(i);
            if ("assistant".equals(msg.role())) {
                return Optional.of(msg.content());
            }
        }
        return Optional.empty();
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append("State{dataKeys=").append(data.keySet());
        sb.append(", history=[");
        for (int i = 0; i < history.size(); i++) {
            if (i > 0) sb.append(", ");
            Message msg = history.get(i);
            sb.append(msg.role()).append(": ").append(msg.content());
        }
        sb.append("]}");
        return sb.toString();
    }
}
