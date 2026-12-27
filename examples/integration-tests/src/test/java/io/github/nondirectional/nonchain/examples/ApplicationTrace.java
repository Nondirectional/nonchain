package io.github.nondirectional.nonchain.examples;

import io.github.nondirectional.nonchain.agent.*;
import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.workflow.WorkflowTrace;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Application projection for a workflow that calls one parent and its writer in each node. */
record ApplicationTrace(List<Span> spans) {
    record Span(String id, String parent, String type) {}

    ApplicationTrace {
        spans = List.copyOf(spans);
    }

    Span byId(String id) {
        return spans.stream().filter(span -> span.id().equals(id)).findFirst().orElseThrow();
    }

    static String node(WorkflowTrace.Context context) {
        return context.runId() + "/node/" + context.step();
    }

    static String agent(RunId runId, long id) {
        return runId + "/span/" + id;
    }

    static ApplicationTrace join(WorkflowTrace<?> workflow, Map<WorkflowTrace.Context, RunResult> calls,
                                 TraceStore store, SessionKey parent, SessionKey child) {
        var spans = new ArrayList<Span>();
        String root = workflow.runId().toString();
        spans.add(new Span(root, null, "graph_run"));
        for (var item : workflow.nodes()) {
            var context = item.context();
            spans.add(new Span(node(context), root, "graph_node"));
            var result = calls.get(context);
            var trace = store.find(parent, result.runId()).orElseThrow();
            append(spans, node(context), trace);
            for (var task : result.children()) {
                var link = task.link();
                var tool = trace.spans().stream().filter(s -> s.kind() == TraceSpan.Kind.TOOL
                        && s.step() == link.step() && s.position() == link.position()
                        && link.runId().toString().equals(s.attributes().get("childRunId"))).findFirst().orElseThrow();
                var writer = store.find(child, link.runId()).orElseThrow();
                var origin = writer.spans().getFirst().attributes();
                if (!trace.runId().equals(link.parentRunId())
                        || !trace.runId().toString().equals(origin.get("parentRunId"))
                        || link.step() != ((Number) origin.get("parentStep")).intValue()
                        || link.position() != ((Number) origin.get("parentPosition")).intValue()) {
                    throw new IllegalStateException("Inconsistent delegation link");
                }
                append(spans, agent(trace.runId(), tool.id()), writer);
            }
        }
        return new ApplicationTrace(spans);
    }

    private static void append(List<Span> spans, String parent, RunTrace trace) {
        for (var span : trace.spans()) {
            String type = switch (span.kind()) {
                case RUN -> "agent_run";
                case MODEL -> "llm";
                case TOOL -> "tool";
                case COMPACTION -> "compaction";
            };
            String owner = span.parentId() == 0 ? parent : agent(trace.runId(), span.parentId());
            spans.add(new Span(agent(trace.runId(), span.id()), owner, type));
        }
    }
}
