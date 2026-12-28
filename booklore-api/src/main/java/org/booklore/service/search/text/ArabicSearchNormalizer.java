package org.booklore.service.search.text;

import java.text.Normalizer;
import java.util.regex.Pattern;

/**
 * Three-tier English + Arabic text normalization pipeline for Maktabah search.
 *
 * <ul>
 *   <li><b>Tier 1 ({@link #normalizeDisplay})</b>: Decomposes broken PDF Arabic Presentation Forms
 *       (NFKC for U+FB50..U+FDFF, U+FE70..U+FEFF and Latin ligatures) while preserving full original
 *       <i>tashkeel</i>, hamza forms, <i>teh marbuta</i> ({@code ة}), <i>alef maqsura</i> ({@code ى}),
 *       and capitalization for exact scholarly matches and clean {@code <mark>} snippets.</li>
 *   <li><b>Tier 2 ({@link #normalizeStandard})</b>: Strips Arabic <i>harakat/tashkeel</i> and
 *       <i>tatweel/kashida</i>, unifies Alef/Hamza forms ({@code أ/إ/آ/ٱ -> ا}), normalizes
 *       Arabic-Indic digits ({@code ٠-٩ / ۰-۹ -> 0-9}), and folds Latin diacritics while keeping
 *       {@code ة != ه} and {@code ى != ي} so minimal pairs like {@code مكتبة} ("library") and
 *       {@code مكتبه} ("his office") never collide.</li>
 *   <li><b>Tier 3 ({@link #normalizeLoose})</b>: Adds colloquial/keyboard Arabic folding
 *       ({@code ة -> ه}, {@code ى/ی -> ي}, {@code ک -> ك}, {@code ؤ -> و}, {@code ئ -> ي}) as the
 *       lowest-ranked fallback attribute.</li>
 * </ul>
 */
public final class ArabicSearchNormalizer {

    private static final Pattern ZERO_WIDTH_AND_CTRL = Pattern.compile("[\\u200B-\\u200F\\u202A-\\u202E\\u2066-\\u2069\\uFEFF\\u00AD]");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern ARABIC_DIACRITICS = Pattern.compile("[\\u0610-\\u061A\\u064B-\\u065F\\u0670\\u06D6-\\u06DC\\u06DF-\\u06E8\\u06EA-\\u06ED]");
    private static final Pattern LATIN_COMBINING_MARKS = Pattern.compile("\\p{InCombiningDiacriticalMarks}+");

    private ArabicSearchNormalizer() {
    }

    /**
     * Tier 1: Display-safe cleanup. Decomposes Arabic Presentation Forms (e.g. PDF {@code ﻻ -> لا})
     * and Latin typographic ligatures ({@code ﬁ -> fi}) without losing Arabic tashkeel or casing.
     */
    public static String normalizeDisplay(String input) {
        if (input == null || input.isBlank()) {
            return "";
        }
        String cleaned = ZERO_WIDTH_AND_CTRL.matcher(input).replaceAll("");
        StringBuilder sb = new StringBuilder(cleaned.length());
        for (int i = 0; i < cleaned.length(); i++) {
            char c = cleaned.charAt(i);
            if (isPresentationFormOrLigature(c)) {
                sb.append(Normalizer.normalize(String.valueOf(c), Normalizer.Form.NFKC));
            } else {
                sb.append(c);
            }
        }
        return WHITESPACE.matcher(sb.toString()).replaceAll(" ").trim();
    }

    /**
     * Tier 2: Canonical unvocalized Arabic + accent-folded Latin.
     * Preserves {@code ة != ه} and {@code ى != ي}.
     */
    public static String normalizeStandard(String input) {
        String display = normalizeDisplay(input);
        if (display.isEmpty()) {
            return "";
        }

        // Strip Arabic harakat/tashkeel first before NFD so Arabic letters like أ/إ/آ are handled explicitly
        String noTashkeel = ARABIC_DIACRITICS.matcher(display).replaceAll("");

        StringBuilder sb = new StringBuilder(noTashkeel.length());
        for (int i = 0; i < noTashkeel.length(); i++) {
            char c = noTashkeel.charAt(i);
            if (c == '\u0640') {
                // Strip Arabic tatweel / kashida (ـ)
                continue;
            }
            sb.append(mapStandardChar(c));
        }

        // Fold Latin combining accents without decomposing Arabic Yeh/Heh pairs
        String folded = foldLatinAccents(sb.toString());
        return WHITESPACE.matcher(folded).replaceAll(" ").trim().toLowerCase();
    }

    /**
     * Tier 3: Loose keyboard/orthographic fallback.
     * Folds {@code ة -> ه}, {@code ى/ی -> ي}, {@code ک -> ك}, {@code ؤ -> و}, {@code ئ -> ي}.
     */
    public static String normalizeLoose(String input) {
        String standard = normalizeStandard(input);
        if (standard.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(standard.length());
        for (int i = 0; i < standard.length(); i++) {
            char c = standard.charAt(i);
            char mapped = switch (c) {
                case '\u0629' -> '\u0647'; // ة -> ه (Teh Marbuta -> Heh)
                case '\u0649', '\u06CC', '\u06D2' -> '\u064A'; // ى / ی -> ي (Alef Maqsura / Farsi Yeh -> Yeh)
                case '\u06A9' -> '\u0643'; // ک -> ك (Keheh -> Kaf)
                case '\u0624' -> '\u0648'; // ؤ -> و (Waw with Hamza -> Waw)
                case '\u0626' -> '\u064A'; // ئ -> ي (Yeh with Hamza -> Yeh)
                case '\u06C1', '\u06BE', '\u06D5' -> '\u0647'; // Heh variants -> ه
                default -> c;
            };
            sb.append(mapped);
        }
        return WHITESPACE.matcher(sb.toString()).replaceAll(" ").trim();
    }

    private static boolean isPresentationFormOrLigature(char c) {
        return (c >= '\uFB00' && c <= '\uFDFF') || (c >= '\uFE70' && c <= '\uFEFF');
    }

    private static char mapStandardChar(char c) {
        // Arabic-Indic digits ٠..٩ (U+0660..U+0669)
        if (c >= '\u0660' && c <= '\u0669') {
            return (char) ('0' + (c - '\u0660'));
        }
        // Extended/Eastern Arabic-Indic digits ۰..۹ (U+06F0..U+06F9)
        if (c >= '\u06F0' && c <= '\u06F9') {
            return (char) ('0' + (c - '\u06F0'));
        }
        return switch (c) {
            // Alef with Hamza above/below, Madda, Wasla, Wavy Hamza -> bare Alef (ا)
            case '\u0622', '\u0623', '\u0625', '\u0671', '\u0672', '\u0673', '\u0675' -> '\u0627';
            default -> c;
        };
    }

    private static String foldLatinAccents(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            // Leave Arabic block untouched by NFD so أ/ؤ/ئ/آ aren't split unexpectedly
            if (c >= '\u0600' && c <= '\u077F') {
                out.append(c);
            } else {
                switch (c) {
                    case 'ø', 'Ø' -> out.append('o');
                    case 'ł', 'Ł' -> out.append('l');
                    case 'æ', 'Æ' -> out.append("ae");
                    case 'œ', 'Œ' -> out.append("oe");
                    case 'ß' -> out.append("ss");
                    default -> {
                        if (c > 127) {
                            String nfd = Normalizer.normalize(String.valueOf(c), Normalizer.Form.NFD);
                            out.append(LATIN_COMBINING_MARKS.matcher(nfd).replaceAll(""));
                        } else {
                            out.append(c);
                        }
                    }
                }
            }
        }
        return out.toString();
    }
}
