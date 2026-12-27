package io.github.nondirectional.nonchain.rag;

import io.github.nondirectional.nonchain.model.Embedding;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Exact scans for small collections. Tokenize Han code points and runs of other letters or digits. */
final class InMemoryRecall {
    private static final Pattern TERM = Pattern.compile("\\p{IsHan}|[\\p{L}\\p{N}&&[^\\p{IsHan}]]+");
    private static final Comparator<SearchResult> BEST_FIRST = Comparator.comparingDouble(SearchResult::score).reversed();
    private static final double K1 = 1.2;
    private static final double B = 0.75;

    private InMemoryRecall() {}

    static Recall rank(List<IndexedDocument> documents, SearchQuery query, RetrievalWindows windows) {
        var chunks = documents.stream().flatMap(document -> document.chunks().stream())
                .filter(chunk -> query.matches(chunk.ref(), chunk.entry())).toList();
        List<SearchResult> vectors = query.hasVector()
                ? chunks.stream().map(chunk -> hit(chunk, cosine(chunk.embedding(), query.embedding())))
                        .sorted(BEST_FIRST).limit(windows.vectorWindow()).toList()
                : List.of();
        return new Recall(vectors, query.hasText() ? bm25(chunks, query.text(), windows.keywordWindow()) : List.of());
    }

    private static SearchResult hit(IndexedChunk chunk, double score) {
        return new SearchResult(chunk.ref(), chunk.entry(), score);
    }

    private static double cosine(Embedding left, Embedding right) {
        double dot = 0;
        double normA = 0;
        double normB = 0;
        for (int i = 0; i < left.dimensions(); i++) {
            double a = left.value(i);
            double b = right.value(i);
            dot += a * b;
            normA += a * a;
            normB += b * b;
        }
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }

    private record Match(IndexedChunk chunk, int length, Map<String, Integer> frequencies) {}

    private static List<SearchResult> bm25(List<IndexedChunk> chunks, String question, int window) {
        var terms = new HashSet<String>();
        var tokenizer = TERM.matcher(question.toLowerCase(Locale.ROOT));
        while (tokenizer.find()) {
            terms.add(tokenizer.group());
        }
        var matched = new ArrayList<Match>();
        var documentsPerTerm = new HashMap<String, Integer>();
        long totalLength = 0;
        for (var chunk : chunks) {
            var match = count(chunk, terms);
            totalLength += match.length();
            if (!match.frequencies().isEmpty()) {
                matched.add(match);
                for (String term : match.frequencies().keySet()) {
                    documentsPerTerm.merge(term, 1, Integer::sum);
                }
            }
        }
        if (matched.isEmpty()) {
            return List.of();
        }
        double average = (double) totalLength / chunks.size();
        var results = new ArrayList<SearchResult>();
        for (var match : matched) {
            double score = 0;
            double lengthPenalty = K1 * (1 - B + B * match.length() / average);
            for (var term : match.frequencies().entrySet()) {
                int df = documentsPerTerm.get(term.getKey());
                int frequency = term.getValue();
                double idf = Math.log1p((chunks.size() - df + 0.5) / (df + 0.5));
                score += idf * frequency * (K1 + 1) / (frequency + lengthPenalty);
            }
            results.add(hit(match.chunk(), score));
        }
        return results.stream().sorted(BEST_FIRST).limit(window).toList();
    }

    private static Match count(IndexedChunk chunk, Set<String> terms) {
        var tokenizer = TERM.matcher(chunk.entry().text().toLowerCase(Locale.ROOT));
        var frequencies = new HashMap<String, Integer>();
        int length = 0;
        while (tokenizer.find()) {
            length++;
            var token = tokenizer.group();
            if (terms.contains(token)) {
                frequencies.merge(token, 1, Integer::sum);
            }
        }
        return new Match(chunk, length, frequencies);
    }
}
