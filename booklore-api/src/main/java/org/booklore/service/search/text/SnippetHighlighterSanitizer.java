package org.booklore.service.search.text;

/**
 * Produces XSS-safe HTML snippets containing only {@code <mark>...</mark>} tags around matched terms.
 */
public final class SnippetHighlighterSanitizer {

    public static final String PRE_SENTINEL = "[[__MKT_HL_OPEN__]]";
    public static final String POST_SENTINEL = "[[__MKT_HL_CLOSE__]]";

    private SnippetHighlighterSanitizer() {
    }

    public static String toSafeHighlightedHtml(String formattedWithSentinels) {
        if (formattedWithSentinels == null || formattedWithSentinels.isEmpty()) {
            return "";
        }
        String escaped = escapeHtml(formattedWithSentinels);
        return escaped
                .replace(PRE_SENTINEL, "<mark>")
                .replace(POST_SENTINEL, "</mark>");
    }

    private static String escapeHtml(String s) {
        StringBuilder out = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }
}
