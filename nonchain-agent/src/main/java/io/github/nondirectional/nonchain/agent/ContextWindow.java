package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.ToLongFunction;

/**
 * Project a completed history onto a working copy. Unlike a live Transcript, an imported history
 * may contain orphaned results or incomplete groups. Discard these without repairing or reordering
 * them. Never pass a pending call or the current user request to this history-only utility.
 */
public final class ContextWindow {
    private ContextWindow() {}

    /** Retain the most recent complete groups that fit, counting system instructions toward the limit. */
    public static List<Message> lastMessages(List<Message> history, int limit) {
        return lastTokens(history, limit, ignored -> 1);
    }

    /**
     * Use additive message costs for history selection only. The model call still needs a full request
     * estimate including tools and protocol overhead. Mandatory system messages must fit on their own.
     */
    public static List<Message> lastTokens(List<Message> history, long limit, ToLongFunction<Message> cost) {
        Objects.requireNonNull(cost, "cost");
        if (limit < 1) {
            throw new IllegalArgumentException("History limit must be positive");
        }
        var source = List.copyOf(history);
        var groups = new ArrayList<List<Message>>();
        long remaining = limit;
        for (int i = 0; i < source.size();) {
            int end = Transcript.groupEnd(source, i);
            if (end < 0) {
                i++;
                continue;
            }
            if (source.get(i).role() == Message.Role.SYSTEM) {
                remaining -= checked(cost, source.get(i));
                if (remaining < 0) {
                    throw new IllegalArgumentException("System instructions exceed the history limit");
                }
            }
            groups.add(source.subList(i, end));
            i = end;
        }
        // Subtract instead of summing a potentially unbounded history. Never retain a partial group.
        int first = groups.size();
        outer: while (first > 0) {
            var group = groups.get(first - 1);
            if (group.getFirst().role() != Message.Role.SYSTEM) {
                for (var message : group) {
                    remaining -= checked(cost, message);
                    if (remaining < 0) {
                        break outer;
                    }
                }
            }
            first--;
        }
        var result = new ArrayList<Message>();
        for (int i = 0; i < groups.size(); i++) {
            var group = groups.get(i);
            if (i >= first || group.getFirst().role() == Message.Role.SYSTEM) {
                result.addAll(group);
            }
        }
        return List.copyOf(result);
    }

    private static long checked(ToLongFunction<Message> cost, Message message) {
        long value = cost.applyAsLong(message);
        if (value < 0) {
            throw new IllegalArgumentException("Negative message cost");
        }
        return value;
    }
}
