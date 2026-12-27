package io.github.nondirectional.nonchain.document;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Tries literal separators in priority order, falling back to Unicode code points.
 * A budget applies to the complete chunk including overlap. Only atomic items and
 * indivisible code points can exceed it. Source positions always identify the original element.
 */
public final class RecursiveCharacterSplitter implements DocumentSplitter {
    private static final List<String> DEFAULTS = List.of("\n\n", "\n", "。", "？", "！", "；", ".", "?", "!", ";", " ", "");
    private static final ContentMeasure POINTS = text -> text.codePointCount(0, text.length());

    private final int size;
    private final int overlap;
    private final List<String> separators;
    private final boolean keep;
    private final ContentMeasure measure;

    private RecursiveCharacterSplitter(Builder builder) {
        size = builder.size;
        overlap = builder.overlap;
        if (size <= 0 || overlap < 0 || overlap >= size) {
            throw new IllegalArgumentException("Require 0 <= chunkOverlap < chunkSize");
        }
        separators = List.copyOf(builder.separators);
        for (String separator : separators) {
            if (separator.codePoints().anyMatch(c -> c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE)) {
                throw new IllegalArgumentException("Separator contains an unpaired surrogate");
            }
        }
        keep = builder.keep;
        measure = Objects.requireNonNull(builder.measure);
    }

    @Override
    public List<TextChunk> split(ParsedDocument document) {
        var result = new ArrayList<TextChunk>();
        for (var element : Chunks.elements(document)) {
            if (element.elementType() == ElementType.TEXT) {
                new Window(element.content()).append(element, result);
            } else {
                var chunk = TextChunk.builder(element.content(), element.elementType()).metadata(element.metadata())
                        .putMetadata("chunkIndex", result.size());
                if (oversized(element)) {
                    chunk.putMetadata("oversized", true);
                }
                result.add(chunk.build());
            }
        }
        return List.copyOf(result);
    }

    @Override
    public boolean oversized(TextChunk part) {
        return part.elementType() != ElementType.IMAGE && cost(part.content()) > size;
    }

    private int cost(String text) {
        int value = measure.measure(text);
        if (value < 0) {
            throw new IllegalArgumentException("Negative content measure");
        }
        return value;
    }

    private record Cut(int end, int next) {}

    private final class Window {
        final String text;
        final int[] offsets;
        final int count;

        Window(String text) {
            this.text = text;
            count = text.codePointCount(0, text.length());
            offsets = new int[count + 1];
            for (int i = 0; i < count; i++) {
                offsets[i + 1] = offsets[i] + Character.charCount(text.codePointAt(offsets[i]));
            }
        }

        void append(TextChunk parent, List<TextChunk> output) {
            int frontier = 0;
            int start = 0;
            while (frontier < count) {
                int limit = start + fit(start, count - start, size, false);
                // Reusing the suffix must leave room for at least one new code point.
                if (limit <= frontier && start < frontier) {
                    start = frontier;
                    limit = start + fit(start, count - start, size, false);
                }
                Cut cut = limit == start ? new Cut(start + 1, start + 1) : boundary(frontier, limit);
                String value = text.substring(offsets[start], offsets[cut.end()]);
                if (measure != POINTS && cut.end() < limit && cost(value) > size) {
                    // Some token measures are not monotonic. Only use a break verified to fit.
                    cut = new Cut(limit, limit);
                    value = text.substring(offsets[start], offsets[limit]);
                }
                if (!value.isBlank() && cut.end() > frontier) {
                    var chunk = TextChunk.builder(value, ElementType.TEXT).metadata(parent.metadata())
                            .putMetadata("chunkIndex", output.size()).putMetadata("partOffset", offsets[start]);
                    if (cost(value) > size) {
                        chunk.putMetadata("oversized", true);
                    }
                    output.add(chunk.build());
                }
                frontier = cut.next();
                start = frontier == count || cut.next() != cut.end() || overlap == 0 ? frontier
                        : frontier - fit(frontier, frontier - start - 1, overlap, true);
            }
        }

        // Bounds are code-point indices. Probe progressively so a small token budget
        // doesn't require measuring the entire remaining document at every step.
        private int fit(int anchor, int available, int budget, boolean suffix) {
            if (measure == POINTS) {
                return Math.min(available, budget);
            }
            int low = 0;
            int high = available;
            int probe = Math.min(high, Math.max(1, budget));
            while (low < high) {
                int first = suffix ? anchor - probe : anchor;
                String candidate = text.substring(offsets[first], offsets[first + probe]);
                if (cost(candidate) <= budget) {
                    low = probe;
                    if (low == high) {
                        break;
                    }
                    probe = (int) Math.min(high, (long) low * 2);
                } else {
                    high = probe - 1;
                    probe = low + (high - low + 1) / 2;
                }
            }
            return low;
        }

        private Cut boundary(int frontier, int limit) {
            if (limit == count) {
                return new Cut(count, count);
            }
            int from = offsets[frontier];
            int to = offsets[limit];
            for (String separator : separators) {
                if (separator.isEmpty()) {
                    break;
                }
                int bound = keep ? to : to + Math.min(text.length() - to, separator.length());
                int index = text.substring(from, bound).lastIndexOf(separator);
                if (index >= 0) {
                    int at = from + index;
                    if (keep && text.substring(from, at + separator.length()).isBlank()) {
                        // A blank-only break would discard a separator or repeat only old text.
                        continue;
                    }
                    int next = Arrays.binarySearch(offsets, frontier, count + 1, at + separator.length());
                    return new Cut(keep ? next : Arrays.binarySearch(offsets, frontier, count + 1, at), next);
                }
            }
            return new Cut(limit, limit);
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private int size = 1000;
        private int overlap = 200;
        private List<String> separators = DEFAULTS;
        private boolean keep = true;
        private ContentMeasure measure = POINTS;

        private Builder() {}

        public Builder chunkSize(int value) {
            size = value;
            return this;
        }

        public Builder chunkOverlap(int value) {
            overlap = value;
            return this;
        }

        public Builder separators(List<String> values) {
            separators = List.copyOf(values);
            return this;
        }

        public Builder keepSeparator(boolean value) {
            keep = value;
            return this;
        }

        public Builder contentMeasure(ContentMeasure value) {
            measure = value;
            return this;
        }

        public RecursiveCharacterSplitter build() {
            return new RecursiveCharacterSplitter(this);
        }
    }
}
