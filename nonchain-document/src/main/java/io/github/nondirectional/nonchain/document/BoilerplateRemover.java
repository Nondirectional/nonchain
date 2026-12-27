package io.github.nondirectional.nonchain.document;

import java.util.List;
import java.util.regex.Pattern;

/** Remove recognizable standalone page markers and notices. Custom patterns replace all defaults. */
public final class BoilerplateRemover implements DocumentCleaner {
    private static final List<Pattern> DEFAULTS = List.of(
            Pattern.compile("^(?:第\\s*\\d+\\s*页|-\\s*\\d+\\s*-)$"),
            Pattern.compile("(?i)^(?:page\\s*\\d+(?:\\s*(?:/|of)\\s*\\d+)?|\\d+\\s*(?:/|of)\\s*\\d+)$"),
            Pattern.compile("(?i)^(?:(?:copyright\\s+|©\\s*)\\d{4}\\b.*|all\\s+rights\\s+reserved\\.?)$"),
            Pattern.compile("(?i)^(?:(?:this document is )?confidential|内部资料|严禁传播|draft|sample)[.。]?$"));
    private final List<Pattern> rules;

    public BoilerplateRemover() {
        rules = DEFAULTS;
    }

    public BoilerplateRemover(Pattern... patterns) {
        rules = List.of(patterns);
    }

    @Override
    public ParsedDocument clean(ParsedDocument document) {
        var result = ParsedDocument.builder(document.metadata());
        for (var element : document.elements()) {
            var value = switch (element) {
                case TextElement text -> text.content();
                case HeadingElement heading -> heading.content();
                default -> null;
            };
            if (value == null || rules.stream().noneMatch(rule -> rule.matcher(value.strip()).find())) {
                result.addElement(element);
            }
        }
        return result.build();
    }
}
