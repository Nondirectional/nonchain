package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;

import java.util.ArrayList;
import java.util.List;

/** Offsets refer to the original message lists, before inserting skills or adding the prefix. */
record ContextSelection(int references, int excerptHistory, int excerptCurrent, int excerptSize,
                        ConversationSummary summary) {
    static final ContextSelection FULL = new ContextSelection(Integer.MAX_VALUE, 0, 0, 0, null);
    // Avoid replacing a short receipt or a public tool status with a less useful marker.
    private static final int SHORT_RECEIPT = 32;
    private static final String OMITTED = "\n[… excerpt …]\n";
    private static final String SUMMARIZED = "[result summarized]";

    ContextSelection retain(int count) {
        return new ContextSelection(count, excerptHistory, excerptCurrent, excerptSize, summary);
    }

    ContextSelection abbreviate(int historyEnd, int currentEnd, int codePoints) {
        return new ContextSelection(references, historyEnd, currentEnd, codePoints, summary);
    }

    ContextSelection summarized(ConversationSummary next) {
        return new ContextSelection(references, excerptHistory, excerptCurrent, excerptSize, next);
    }

    List<Message> history(List<Message> source) {
        int from = summary == null ? 0 : summary.historyEnd();
        return project(source, from, excerptHistory, 0, null);
    }

    List<Message> current(List<Message> source, RunState state) {
        return project(source, 0, excerptCurrent, summary == null ? 0 : summary.toolGroups(), state);
    }

    static boolean canSummarizeResult(Message message, RunState state) {
        if (message.role() != Message.Role.TOOL || state != null && state.isBackgroundReceipt(message)) {
            return false;
        }
        var text = message.text();
        return text.length() > 2 * SHORT_RECEIPT || text.codePointCount(0, text.length()) > SHORT_RECEIPT;
    }

    private List<Message> project(List<Message> source, int from, int end, int summarizedGroups, RunState state) {
        var visible = from == 0 ? source : source.subList(from, source.size());
        if (from >= end && summarizedGroups == 0) {
            return visible;
        }
        ArrayList<Message> copy = null;
        int group = 0;
        for (int i = from; i < source.size(); i++) {
            var message = source.get(i);
            if (!message.toolCalls().isEmpty()) {
                group++;
            }
            if (!canSummarizeResult(message, state)) {
                continue;
            }
            var text = message.text();
            String replacement = null;
            if (group <= summarizedGroups) {
                replacement = SUMMARIZED;
            } else if (i < end && text.length() > (long) excerptSize + OMITTED.length()) {
                int points = text.codePointCount(0, text.length());
                if (points > (long) excerptSize + OMITTED.length()) {
                    int front = excerptSize / 2;
                    int back = excerptSize - front;
                    replacement = text.substring(0, text.offsetByCodePoints(0, front)) + OMITTED
                            + text.substring(text.offsetByCodePoints(text.length(), -back));
                }
            }
            if (replacement != null) {
                if (copy == null) {
                    copy = new ArrayList<>(visible);
                }
                copy.set(i - from, Message.toolResult(message.toolCallId(), replacement));
            }
        }
        return copy == null ? visible : List.copyOf(copy);
    }

    @Override
    public String toString() {
        return "ContextSelection[redacted]";
    }
}
