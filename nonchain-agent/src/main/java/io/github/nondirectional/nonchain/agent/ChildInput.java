package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.UnaryOperator;

/** Capture while the parent is executing this group, before the driver may advance to another step. */
final class ChildInput {
    private final ContextSnapshot context;
    private final List<Message> interactions;
    private final List<RunSkills.Loaded> skills;

    ChildInput(Run parent, Delegation target) {
        context = target.inheritContext
                ? ContextSnapshot.of("", parent.context.referenceData()) : ContextSnapshot.empty();
        if (target.history == null) {
            interactions = List.of();
        } else {
            var source = new ArrayList<>(parent.session.transcript().entries());
            source.addAll(parent.state.additions());
            // Give repeated uses of one immutable Message distinct positions in the selector's view.
            interactions = source.stream().map(m -> new Message(m.role(), m.parts(), m.toolCalls(), m.toolCallId()))
                    .toList();
        }
        skills = parent.skills.selected(target.userSkills);
    }

    void load(Run parent, Run child, Delegation target, ToolAuthorization policy) {
        child.requireDelegation();
        child.context = context;
        if (target.history != null && child.session.transcript().entries().isEmpty()) {
            child.inheritedHistory = select(target.history);
        }
        child.requireDelegation();
        child.skills.inherit(parent, child, skills, policy);
        child.requireDelegation();
    }

    private List<Message> select(UnaryOperator<List<Message>> selector) {
        var selected = List.copyOf(selector.apply(interactions));
        var positions = new IdentityHashMap<Message, Integer>();
        for (int i = 0; i < selected.size(); i++) {
            positions.put(selected.get(i), i);
        }
        var safe = new ArrayList<Message>();
        for (int start = 0; start < interactions.size();) {
            int end = Transcript.groupEnd(interactions, start);
            if (end < 0) {
                throw new IllegalStateException("Invalid parent interaction group");
            }
            // Emit only original groups in original order. Never join two groups by a reusable call ID.
            var first = positions.get(interactions.get(start));
            if (first != null && intact(positions, start, end, first)) {
                safe.addAll(interactions.subList(start, end));
            }
            start = end;
        }
        return List.copyOf(safe);
    }

    private boolean intact(IdentityHashMap<Message, Integer> positions, int start, int end, int first) {
        for (int i = start + 1; i < end; i++) {
            if (positions.getOrDefault(interactions.get(i), -1) != first + (i - start)) {
                return false;
            }
        }
        return true;
    }
}
