package io.github.nondirectional.nonchain.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Ordered incremental output. A single provider chunk may contribute several deltas. */
public sealed interface ModelDelta {
    record Text(String value) implements ModelDelta {
        public Text {
            Objects.requireNonNull(value, "value");
        }

        @Override
        public String toString() {
            return "Text[length=" + value.length() + "]";
        }
    }

    record Thinking(String value) implements ModelDelta {
        public Thinking {
            Objects.requireNonNull(value, "value");
        }

        @Override
        public String toString() {
            return "Thinking[length=" + value.length() + "]";
        }
    }

    /** The index is stable within one response. Later chunks may omit the ID and name. */
    record ToolFragment(int index, String id, String name, String argumentsDelta) implements ModelDelta {
        public ToolFragment {
            if (index < 0) {
                throw new IllegalArgumentException("Tool call index must be nonnegative");
            }
        }

        @Override
        public String toString() {
            return "ToolFragment[index=" + index + "]";
        }
    }

    record Finished(StopReason reason) implements ModelDelta {
        public Finished {
            Objects.requireNonNull(reason, "reason");
        }
    }

    /** Split one chunk in field order. Absent fields and empty chunks produce no events. */
    static List<ModelDelta> split(String text, String thinking, List<ToolFragment> tools, StopReason reason) {
        var deltas = new ArrayList<ModelDelta>();
        if (text != null && !text.isEmpty()) {
            deltas.add(new Text(text));
        }
        if (thinking != null && !thinking.isEmpty()) {
            deltas.add(new Thinking(thinking));
        }
        if (tools != null) {
            deltas.addAll(tools);
        }
        if (reason != null) {
            deltas.add(new Finished(reason));
        }
        return List.copyOf(deltas);
    }
}
