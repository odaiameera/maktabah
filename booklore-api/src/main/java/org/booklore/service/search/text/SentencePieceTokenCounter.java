package org.booklore.service.search.text;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * Pure-Java SentencePiece Unigram (Viterbi) tokenizer backed by the official
 * {@code nomic-ai/nomic-embed-text-v2-moe} 250k vocabulary ({@code /search/nomic-v2-moe-vocab.tsv.gz}).
 *
 * <p>Uses zero native JNI libraries so it runs identically on Alpine Linux ({@code musl} libc in
 * {@code eclipse-temurin:25-jre-alpine}), Debian/Ubuntu, Windows, x86_64, and ARM64 with zero
 * runtime network downloads.</p>
 */
@Slf4j
@Component
public class SentencePieceTokenCounter {

    private static final String VOCAB_RESOURCE = "/search/nomic-v2-moe-vocab.tsv.gz";
    private static final char METASPACE = '\u2581'; // ▁
    private static final float UNK_PENALTY = -18.0f;

    // Spring may keep several application contexts alive in the same JVM.
    // Share the read-only 250k-piece dictionary, but keep tokenization state local to each call.
    private record Vocabulary(Map<String, Float> scores, int maxPieceLength) {}

    private static final class Bundled {
        static final Vocabulary VOCABULARY = loadVocabulary(VOCAB_RESOURCE);
    }

    private final Vocabulary vocabulary;

    public SentencePieceTokenCounter() {
        vocabulary = Bundled.VOCABULARY;
    }

    SentencePieceTokenCounter(String resourcePath) {
        vocabulary = loadVocabulary(resourcePath);
    }

    private static Vocabulary loadVocabulary(String resourcePath) {
        Map<String, Float> scores = new HashMap<>(262_144);
        int maxLen = 1;
        boolean loaded = false;
        try (InputStream raw = SentencePieceTokenCounter.class.getResourceAsStream(resourcePath)) {
            if (raw != null) {
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(new GZIPInputStream(raw), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        int tab = line.lastIndexOf('\t');
                        if (tab <= 0) {
                            continue;
                        }
                        String piece = line.substring(0, tab);
                        float score = Float.parseFloat(line.substring(tab + 1));
                        scores.put(piece, score);
                        if (piece.length() > maxLen && piece.length() <= 64) {
                            maxLen = piece.length();
                        }
                    }
                    loaded = !scores.isEmpty();
                }
            }
        } catch (Exception e) {
            log.warn("Could not load bundled SentencePiece vocabulary ({}), falling back to conservative UTF-8 subword estimator: {}",
                    resourcePath, e.getMessage());
        }
        if (loaded) {
            log.info("Loaded pure-Java SentencePiece Unigram vocabulary for nomic-embed-text-v2-moe ({} pieces, maxLen={})",
                    scores.size(), maxLen);
            return new Vocabulary(Collections.unmodifiableMap(scores), maxLen);
        }
        return new Vocabulary(Map.of(), 1);
    }

    public boolean isExactVocabLoaded() {
        return !vocabulary.scores().isEmpty();
    }

    /**
     * Counts exact SentencePiece Unigram tokens (excluding BOS/EOS special tokens; add +2 if accounting for [CLS]/[SEP]).
     */
    public int countTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        if (!isExactVocabLoaded()) {
            return estimateConservativeTokens(text);
        }
        return tokenizePieces(text).size();
    }

    /**
     * Counts total sequence tokens including BOS/EOS framing (+2) and an optional prefix (such as
     * {@code "search_document: "}).
     */
    public int countModelInputTokens(String prefix, String text) {
        String combined = (prefix == null || prefix.isEmpty()) ? text : (prefix + text);
        return countTokens(combined) + 2;
    }

    /**
     * Runs Viterbi maximum-log-likelihood Unigram segmentation matching SentencePiece's NFKC + Metaspace pipeline.
     */
    public List<String> tokenizePieces(String text) {
        if (text == null || text.isEmpty()) {
            return List.of();
        }
        String normalized = Normalizer.normalize(text.trim(), Normalizer.Form.NFKC);
        if (normalized.isEmpty()) {
            return List.of();
        }
        if (!isExactVocabLoaded()) {
            // Fallback word/character split
            int est = estimateConservativeTokens(normalized);
            List<String> dummy = new ArrayList<>(est);
            for (int i = 0; i < est; i++) {
                dummy.add("t");
            }
            return dummy;
        }

        // Replace whitespace runs with SentencePiece Metaspace (▁) and prepend ▁
        StringBuilder sp = new StringBuilder(normalized.length() + 4);
        sp.append(METASPACE);
        boolean prevSpace = false;
        for (int i = 0; i < normalized.length(); i++) {
            char c = normalized.charAt(i);
            if (Character.isWhitespace(c)) {
                if (!prevSpace) {
                    sp.append(METASPACE);
                    prevSpace = true;
                }
            } else {
                sp.append(c);
                prevSpace = false;
            }
        }

        String input = sp.toString();
        int n = input.length();
        float[] bestScore = new float[n + 1];
        int[] bestPrev = new int[n + 1];
        bestScore[0] = 0.0f;
        for (int i = 1; i <= n; i++) {
            bestScore[i] = Float.NEGATIVE_INFINITY;
            bestPrev[i] = i - 1;
        }

        for (int i = 0; i < n; i++) {
            float base = bestScore[i];
            if (base == Float.NEGATIVE_INFINITY) {
                continue;
            }
            int limit = Math.min(n, i + vocabulary.maxPieceLength());
            boolean matchedSingleCodePoint = false;
            for (int j = i + 1; j <= limit; j++) {
                // Avoid splitting UTF-16 surrogate pairs mid-codepoint
                if (j < n && Character.isHighSurrogate(input.charAt(j - 1)) && Character.isLowSurrogate(input.charAt(j))) {
                    continue;
                }
                String sub = input.substring(i, j);
                Float pieceScore = vocabulary.scores().get(sub);
                if (pieceScore != null) {
                    if (j == i + 1 || (j == i + 2 && Character.isSurrogatePair(input.charAt(i), input.charAt(i + 1)))) {
                        matchedSingleCodePoint = true;
                    }
                    float cand = base + pieceScore;
                    if (cand > bestScore[j]) {
                        bestScore[j] = cand;
                        bestPrev[j] = i;
                    }
                }
            }
            if (!matchedSingleCodePoint) {
                int step = (i + 1 < n && Character.isSurrogatePair(input.charAt(i), input.charAt(i + 1))) ? 2 : 1;
                // Unknown codepoints fall back to UTF-8 bytes in SentencePiece (1..4 byte tokens)
                int utf8Bytes = input.substring(i, i + step).getBytes(StandardCharsets.UTF_8).length;
                float cand = base + (UNK_PENALTY * utf8Bytes);
                if (cand > bestScore[i + step]) {
                    bestScore[i + step] = cand;
                    bestPrev[i + step] = i;
                }
            }
        }

        List<String> reversed = new ArrayList<>(Math.max(4, n / 3));
        int cur = n;
        while (cur > 0) {
            int prev = bestPrev[cur];
            String piece = input.substring(prev, cur);
            if (!vocabulary.scores().containsKey(piece)) {
                int utf8Bytes = piece.getBytes(StandardCharsets.UTF_8).length;
                for (int b = 0; b < utf8Bytes; b++) {
                    reversed.add("<unk>");
                }
            } else {
                reversed.add(piece);
            }
            cur = prev;
        }
        java.util.Collections.reverse(reversed);
        return reversed;
    }

    /**
     * Conservative script-aware fallback used only if the gzipped vocab resource is absent.
     * Accounts for Arabic diacritics and non-ASCII subword expansion so chunks never exceed 512 tokens.
     */
    static int estimateConservativeTokens(String text) {
        int units = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '\u0610' && c <= '\u065F' || c == '\u0670') {
                // Arabic diacritics often force subword splits
                units += 4;
            } else if (c >= '\u0600' && c <= '\u06FF') {
                // Arabic letters (~1.8-2.2 chars/token)
                units += 2;
            } else if (c > 127) {
                units += 3;
            } else {
                units += 1;
            }
        }
        return Math.max(1, (units + 2) / 3);
    }
}
