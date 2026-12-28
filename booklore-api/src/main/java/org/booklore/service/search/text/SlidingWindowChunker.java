package org.booklore.service.search.text;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Splits extracted page or chapter prose into overlapping chunks bounded strictly by
 * {@link SentencePieceTokenCounter} token counts so inputs never exceed
 * {@code nomic-embed-text-v2-moe}'s 512-token context window—even on heavily vocalized Arabic text.
 */
@Component
public class SlidingWindowChunker {

    /**
     * Sentence/clause split boundaries covering English and Arabic punctuation:
     * paragraph breaks, periods, question marks (? / ؟), exclamation, Urdu/Arabic full stop (۔),
     * semicolon (; / ؛), and newlines.
     */
    private static final Pattern SENTENCE_BOUNDARY = Pattern.compile(
            "(?<=\\n\\s*\\n)|(?<=[.!?؟۔؛;])\\s+|(?<=\\n)"
    );
    private static final Pattern WORD_SPLIT = Pattern.compile("\\s+");

    private final SentencePieceTokenCounter tokenCounter;

    public SlidingWindowChunker(SentencePieceTokenCounter tokenCounter) {
        this.tokenCounter = tokenCounter;
    }

    public record SourceBlock(
            String rawText,
            Integer pageNumber,
            Integer spineIndex,
            String spineHref,
            String chapterTitle
    ) {
    }

    public List<PassageChunk> chunkBlocks(List<SourceBlock> blocks, int maxTokens, int overlapTokens) {
        int safeMaxTokens = Math.max(64, Math.min(maxTokens, 430));
        int safeOverlap = Math.max(0, Math.min(overlapTokens, safeMaxTokens / 3));

        List<PassageChunk> chunks = new ArrayList<>();
        int seq = 0;

        for (SourceBlock block : blocks) {
            String display = ArabicSearchNormalizer.normalizeDisplay(block.rawText());
            if (display.isBlank()) {
                continue;
            }

            List<Unit> units = splitIntoBoundedUnits(display, safeMaxTokens);
            int start = 0;
            while (start < units.size()) {
                int currentTokens = 0;
                int end = start;
                StringBuilder sb = new StringBuilder();

                while (end < units.size()) {
                    Unit u = units.get(end);
                    int extra = (sb.isEmpty() ? 0 : 1) + u.tokens();
                    if (!sb.isEmpty() && currentTokens + extra > safeMaxTokens) {
                        break;
                    }
                    if (!sb.isEmpty()) {
                        sb.append(' ');
                    }
                    sb.append(u.text());
                    currentTokens += extra;
                    end++;
                }

                String chunkText = sb.toString().trim();
                if (!chunkText.isEmpty()) {
                    int exactTokens = tokenCounter.countTokens(chunkText);
                    // Defensive guard: if joining changed subword merges slightly over safeMaxTokens, trim tail words
                    while (exactTokens > safeMaxTokens && chunkText.contains(" ")) {
                        int lastSpace = chunkText.lastIndexOf(' ');
                        chunkText = chunkText.substring(0, lastSpace).trim();
                        exactTokens = tokenCounter.countTokens(chunkText);
                    }

                    chunks.add(PassageChunk.builder()
                            .sequenceIndex(seq++)
                            .pageNumber(block.pageNumber())
                            .spineIndex(block.spineIndex())
                            .spineHref(block.spineHref())
                            .chapterTitle(block.chapterTitle())
                            .snippetAnchor(extractAnchor(chunkText))
                            .text(chunkText)
                            .textStandard(ArabicSearchNormalizer.normalizeStandard(chunkText))
                            .textLoose(ArabicSearchNormalizer.normalizeLoose(chunkText))
                            .tokenCount(exactTokens)
                            .build());
                }

                if (end >= units.size()) {
                    break;
                }

                // Step backward from 'end' to preserve ~safeOverlap tokens of context
                int overlapAccum = 0;
                int nextStart = end;
                while (nextStart > start + 1 && overlapAccum < safeOverlap) {
                    int candidateTokens = units.get(nextStart - 1).tokens();
                    if (overlapAccum + candidateTokens > safeOverlap && overlapAccum > 0) {
                        break;
                    }
                    overlapAccum += candidateTokens;
                    nextStart--;
                }
                start = Math.max(start + 1, nextStart);
            }
        }

        return chunks;
    }

    private List<Unit> splitIntoBoundedUnits(String text, int maxTokens) {
        String[] rawSentences = SENTENCE_BOUNDARY.split(text);
        List<Unit> result = new ArrayList<>(rawSentences.length);
        for (String raw : rawSentences) {
            String trimmed = raw.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            int tokens = tokenCounter.countTokens(trimmed);
            if (tokens <= maxTokens) {
                result.add(new Unit(trimmed, tokens));
            } else {
                // Split very long run-on sentences (common in classical unpunctuated Arabic prose) by words
                splitByWords(trimmed, maxTokens, result);
            }
        }
        return result;
    }

    private void splitByWords(String sentence, int maxTokens, List<Unit> out) {
        String[] words = WORD_SPLIT.split(sentence);
        int targetSubUnit = Math.max(32, maxTokens / 2);
        StringBuilder sb = new StringBuilder();
        int accum = 0;

        for (String word : words) {
            if (word.isEmpty()) {
                continue;
            }
            int wt = tokenCounter.countTokens(word);
            if (wt > maxTokens) {
                if (!sb.isEmpty()) {
                    String s = sb.toString();
                    out.add(new Unit(s, tokenCounter.countTokens(s)));
                    sb.setLength(0);
                    accum = 0;
                }
                splitOversizedToken(word, targetSubUnit, out);
                continue;
            }
            if (!sb.isEmpty() && accum + wt + 1 > targetSubUnit) {
                String s = sb.toString();
                out.add(new Unit(s, tokenCounter.countTokens(s)));
                sb.setLength(0);
                accum = 0;
            }
            if (!sb.isEmpty()) {
                sb.append(' ');
                accum += 1;
            }
            sb.append(word);
            accum += wt;
        }
        if (!sb.isEmpty()) {
            String s = sb.toString();
            out.add(new Unit(s, tokenCounter.countTokens(s)));
        }
    }

    private void splitOversizedToken(String token, int maxTokens, List<Unit> out) {
        int stepChars = Math.max(16, maxTokens);
        int i = 0;
        while (i < token.length()) {
            int end = Math.min(token.length(), i + stepChars);
            if (end < token.length() && Character.isHighSurrogate(token.charAt(end - 1))) {
                end--;
            }
            String sub = token.substring(i, end);
            while (tokenCounter.countTokens(sub) > maxTokens && sub.length() > 4) {
                int half = sub.length() / 2;
                if (Character.isHighSurrogate(sub.charAt(half - 1))) {
                    half--;
                }
                sub = sub.substring(0, Math.max(1, half));
            }
            out.add(new Unit(sub, tokenCounter.countTokens(sub)));
            i += sub.length();
        }
    }

    private static String extractAnchor(String text) {
        Matcher m = WORD_SPLIT.matcher(text);
        int words = 0;
        int cut = text.length();
        while (m.find()) {
            words++;
            if (words >= 8) {
                cut = m.start();
                break;
            }
        }
        String anchor = text.substring(0, Math.min(cut, 96)).trim();
        return anchor;
    }

    private record Unit(String text, int tokens) {
    }
}
