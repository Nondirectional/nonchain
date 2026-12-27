package io.github.nondirectional.nonchain.elasticsearch;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.nondirectional.nonchain.rag.MetadataFilter;

import java.util.Locale;

import static io.github.nondirectional.nonchain.elasticsearch.EsTransport.JSON;
import static io.github.nondirectional.nonchain.rag.MetadataFilter.Operator;

/** Data keys are term values, never paths or script fragments. */
final class EsFilters {
    private static final String FIELD = "chunks.fields";

    private EsFilters() {}

    static ObjectNode compile(MetadataFilter predicate) {
        return switch (predicate.type()) {
            case CONDITION -> {
                var nested = attribute(predicate);
                // Missing keys also satisfy NE, so negate the entire nested match.
                yield predicate.operator() == Operator.NE ? negate(nested) : nested;
            }
            case NOT -> negate(compile(predicate.children().getFirst()));
            case AND, OR -> {
                var query = JSON.createObjectNode();
                var bool = query.putObject("bool");
                boolean any = predicate.type() == MetadataFilter.Type.OR;
                var terms = bool.putArray(any ? "should" : "filter");
                for (var child : predicate.children()) {
                    terms.add(compile(child));
                }
                if (any) {
                    bool.put("minimum_should_match", 1);
                }
                yield query;
            }
        };
    }

    private static ObjectNode negate(ObjectNode predicate) {
        var query = JSON.createObjectNode();
        query.putObject("bool").putArray("must_not").add(predicate);
        return query;
    }

    private static ObjectNode attribute(MetadataFilter predicate) {
        var query = JSON.createObjectNode();
        var nested = query.putObject("nested").put("path", FIELD).put("score_mode", "none");
        var filters = nested.putObject("query").putObject("bool").putArray("filter");
        filters.addObject().putObject("term").put(FIELD + ".k", EsFields.keyword(predicate.key()));
        switch (predicate.operator()) {
            case EXISTS -> { /* Every stored field has a scalar value. */ }
            case IN -> {
                var bool = filters.addObject().putObject("bool").put("minimum_should_match", 1);
                var values = bool.putArray("should");
                for (var choice : (Iterable<?>) predicate.value()) {
                    values.add(comparison(Operator.EQ, choice));
                }
            }
            default -> filters.add(comparison(predicate.operator(), predicate.value()));
        }
        return query;
    }

    private static ObjectNode comparison(Operator op, Object value) {
        var query = JSON.createObjectNode();
        String name;
        Object argument;
        if (value instanceof String text) {
            name = FIELD + ".s";
            argument = EsFields.keyword(text);
        } else if (value instanceof Number number) {
            name = FIELD + ".n";
            argument = EsFields.numericKey(number);
        } else {
            name = FIELD + ".b";
            argument = value;
        }
        if (op == Operator.EQ || op == Operator.NE) {
            query.putObject("term").set(name, JSON.valueToTree(argument));
        } else {
            query.putObject("range").putObject(name)
                    .set(op.name().toLowerCase(Locale.ROOT), JSON.valueToTree(argument));
        }
        return query;
    }
}
