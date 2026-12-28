package org.booklore.service.search.index;

import lombok.RequiredArgsConstructor;
import org.booklore.model.entity.*;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.SearchAggregateType;
import org.booklore.service.search.text.ArabicSearchNormalizer;
import org.booklore.service.search.text.PassageChunk;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.ZoneOffset;
import java.util.*;

@Component
@RequiredArgsConstructor
public class SearchDocumentMapper {

    private final ObjectMapper objectMapper;

    private static Map<String, Object> lexicalDocument(String id) {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("id", id);
        // Meilisearch's userProvided embedder requires an explicit null until Ollama supplies the vector.
        doc.put("_vectors", Collections.singletonMap(MeilisearchSchemaInitializer.EMBEDDER_NAME, null));
        return doc;
    }

    public Map<String, Object> toBookDocument(BookEntity book) {
        BookMetadataEntity m = book.getMetadata();
        String title = m != null && m.getTitle() != null ? ArabicSearchNormalizer.normalizeDisplay(m.getTitle()) : "";
        String subtitle = m != null && m.getSubtitle() != null ? ArabicSearchNormalizer.normalizeDisplay(m.getSubtitle()) : null;
        String description = m != null && m.getDescription() != null ? ArabicSearchNormalizer.normalizeDisplay(m.getDescription()) : null;
        String seriesName = m != null && m.getSeriesName() != null ? ArabicSearchNormalizer.normalizeDisplay(m.getSeriesName()) : null;

        List<String> authors = extractAuthors(m);
        List<String> authorsStandard = authors.stream().map(ArabicSearchNormalizer::normalizeStandard).toList();
        List<String> authorsLoose = authors.stream().map(ArabicSearchNormalizer::normalizeLoose).toList();

        List<String> categories = extractCategories(m);
        List<String> tags = extractTags(m);
        List<String> moods = extractMoods(m);
        List<String> bookTypes = book.getBookFiles() == null ? List.of() :
                book.getBookFiles().stream()
                        .filter(BookFileEntity::isBookFormat)
                        .map(bf -> bf.getBookType().name())
                        .distinct()
                        .toList();

        Map<String, Object> doc = lexicalDocument(bookDocId(book.getId()));
        doc.put("bookId", book.getId());
        doc.put("libraryId", book.getLibrary().getId());
        doc.put("title", title);
        doc.put("titleStandard", ArabicSearchNormalizer.normalizeStandard(title));
        doc.put("titleLoose", ArabicSearchNormalizer.normalizeLoose(title));
        doc.put("subtitle", subtitle);
        doc.put("seriesName", seriesName);
        doc.put("seriesNumber", m != null ? m.getSeriesNumber() : null);
        doc.put("authors", authors);
        doc.put("authorsStandard", authorsStandard);
        doc.put("authorsLoose", authorsLoose);
        doc.put("categories", categories);
        doc.put("categoriesLower", toLowerList(categories));
        doc.put("tags", tags);
        doc.put("tagsLower", toLowerList(tags));
        doc.put("moods", moods);
        doc.put("moodsLower", toLowerList(moods));
        doc.put("description", description);
        doc.put("descriptionStandard", description != null ? ArabicSearchNormalizer.normalizeStandard(description) : null);
        doc.put("publisher", m != null ? m.getPublisher() : null);
        doc.put("isbn13", m != null ? m.getIsbn13() : null);
        doc.put("isbn10", m != null ? m.getIsbn10() : null);
        doc.put("language", m != null ? m.getLanguage() : null);
        doc.put("publishedYear", m != null && m.getPublishedDate() != null ? m.getPublishedDate().getYear() : null);
        doc.put("bookTypes", bookTypes);
        doc.put("coverUpdatedOn", book.getBookCoverHash());
        doc.put("addedOnEpoch", book.getAddedOn() != null ? book.getAddedOn().getEpochSecond() : 0L);
        applyRestrictionMetadata(doc, m);
        return doc;
    }

    public String buildBookEmbeddingPrompt(BookEntity book) {
        BookMetadataEntity m = book.getMetadata();
        StringBuilder sb = new StringBuilder(512);
        if (m != null) {
            if (m.getTitle() != null) sb.append(ArabicSearchNormalizer.normalizeDisplay(m.getTitle()));
            if (m.getSubtitle() != null && !m.getSubtitle().isBlank()) {
                sb.append(" — ").append(ArabicSearchNormalizer.normalizeDisplay(m.getSubtitle()));
            }
            List<String> authors = extractAuthors(m);
            if (!authors.isEmpty()) {
                sb.append(". Authors: ").append(String.join(", ", authors));
            }
            if (m.getSeriesName() != null && !m.getSeriesName().isBlank()) {
                sb.append(". Series: ").append(ArabicSearchNormalizer.normalizeDisplay(m.getSeriesName()));
            }
            List<String> cats = extractCategories(m);
            if (!cats.isEmpty()) {
                sb.append(". Categories: ").append(String.join(", ", cats));
            }
            if (m.getDescription() != null && !m.getDescription().isBlank()) {
                String desc = ArabicSearchNormalizer.normalizeDisplay(m.getDescription());
                sb.append(". ").append(desc.length() > 900 ? desc.substring(0, 900) : desc);
            }
        }
        return sb.toString().trim();
    }

    public Map<String, Object> toPassageDocument(BookEntity book, BookFileEntity file, PassageChunk chunk) {
        BookMetadataEntity m = book.getMetadata();
        String bookTitle = m != null && m.getTitle() != null ? ArabicSearchNormalizer.normalizeDisplay(m.getTitle()) : file.getFileName();
        List<String> authors = extractAuthors(m);
        BookFileEntity primary = book.getPrimaryBookFile();
        boolean isPrimary = primary != null && Objects.equals(primary.getId(), file.getId());

        Map<String, Object> doc = lexicalDocument(passageDocId(file.getId(), chunk.sequenceIndex()));
        doc.put("bookId", book.getId());
        doc.put("bookFileId", file.getId());
        doc.put("libraryId", book.getLibrary().getId());
        doc.put("bookType", file.getBookType().name());
        doc.put("isPrimaryFormat", isPrimary);
        doc.put("formatRank", computeFormatRank(book, file));
        doc.put("bookTitle", bookTitle);
        doc.put("authors", authors);
        doc.put("coverUpdatedOn", book.getBookCoverHash());
        doc.put("language", m != null ? m.getLanguage() : null);
        doc.put("chapterTitle", chunk.chapterTitle());
        doc.put("chapterTitleStandard", chunk.chapterTitle() != null ? ArabicSearchNormalizer.normalizeStandard(chunk.chapterTitle()) : null);
        doc.put("pageNumber", chunk.pageNumber());
        doc.put("spineIndex", chunk.spineIndex());
        doc.put("spineHref", chunk.spineHref());
        doc.put("snippetAnchor", chunk.snippetAnchor());
        doc.put("text", chunk.text());
        doc.put("textStandard", chunk.textStandard());
        doc.put("textLoose", chunk.textLoose());
        doc.put("categoriesLower", toLowerList(extractCategories(m)));
        doc.put("tagsLower", toLowerList(extractTags(m)));
        doc.put("moodsLower", toLowerList(extractMoods(m)));
        applyRestrictionMetadata(doc, m);
        return doc;
    }

    public String buildPassageEmbeddingPrompt(String bookTitle, String chapterTitle, String passageText) {
        StringBuilder sb = new StringBuilder(passageText.length() + 128);
        if (bookTitle != null && !bookTitle.isBlank()) {
            sb.append(bookTitle.length() > 80 ? bookTitle.substring(0, 80) : bookTitle);
            if (chapterTitle != null && !chapterTitle.isBlank()) {
                sb.append(" | ").append(chapterTitle.length() > 60 ? chapterTitle.substring(0, 60) : chapterTitle);
            }
            sb.append(": ");
        }
        sb.append(passageText);
        return sb.toString();
    }

    public Map<String, Object> toEpubAnnotationNoteDoc(AnnotationEntity annot) {
        return buildNoteDoc(
                noteDocId(SearchAggregateType.EPUB_ANNOT, String.valueOf(annot.getId())),
                SearchAggregateType.EPUB_ANNOT.name(),
                annot.getId(),
                annot.getVersion(),
                annot.getUser().getId(),
                annot.getBook(),
                annot.getText(),
                annot.getNote(),
                annot.getChapterTitle(),
                annot.getCfi(),
                null,
                annot.getColor(),
                annot.getUpdatedAt() != null ? annot.getUpdatedAt().toEpochSecond(ZoneOffset.UTC) : 0L
        );
    }

    public Map<String, Object> toBookNoteV2Doc(BookNoteV2Entity note) {
        return buildNoteDoc(
                noteDocId(SearchAggregateType.NOTE_V2, String.valueOf(note.getId())),
                SearchAggregateType.NOTE_V2.name(),
                note.getId(),
                note.getVersion(),
                note.getUser().getId(),
                note.getBook(),
                note.getSelectedText(),
                note.getNoteContent(),
                note.getChapterTitle(),
                note.getCfi(),
                null,
                note.getColor(),
                note.getUpdatedAt() != null ? note.getUpdatedAt().toEpochSecond(ZoneOffset.UTC) : 0L
        );
    }

    public Map<String, Object> toLegacyBookNoteDoc(BookNoteEntity note) {
        String combinedNote = (note.getTitle() != null && !note.getTitle().isBlank())
                ? note.getTitle() + " — " + note.getContent()
                : note.getContent();
        return buildNoteDoc(
                noteDocId(SearchAggregateType.BOOK_NOTE, String.valueOf(note.getId())),
                SearchAggregateType.BOOK_NOTE.name(),
                note.getId(),
                null,
                note.getUser().getId(),
                note.getBook(),
                null,
                combinedNote,
                note.getTitle(),
                null,
                null,
                null,
                note.getUpdatedAt() != null ? note.getUpdatedAt().toEpochSecond(ZoneOffset.UTC) : 0L
        );
    }

    public List<Map<String, Object>> toPdfAnnotationDocs(PdfAnnotationEntity pdfAnnot) {
        List<Map<String, Object>> docs = new ArrayList<>();
        String rawJson = pdfAnnot.getData();
        if (rawJson == null || rawJson.isBlank()) {
            return docs;
        }
        try {
            JsonNode root = objectMapper.readTree(rawJson);
            List<ExtractedPdfNote> notes = new ArrayList<>();
            collectPdfAnnotationTexts(root, null, notes);
            long updatedEpoch = pdfAnnot.getUpdatedAt() != null
                    ? pdfAnnot.getUpdatedAt().toEpochSecond(ZoneOffset.UTC)
                    : 0L;
            for (int i = 0; i < notes.size(); i++) {
                ExtractedPdfNote item = notes.get(i);
                String docId = noteDocId(SearchAggregateType.PDF_ANNOT, pdfAnnot.getId() + "_" + i);
                docs.add(buildNoteDoc(
                        docId,
                        SearchAggregateType.PDF_ANNOT.name(),
                        pdfAnnot.getId(),
                        pdfAnnot.getVersion(),
                        pdfAnnot.getUser().getId(),
                        pdfAnnot.getBook(),
                        item.selectedText(),
                        item.comment(),
                        item.pageNumber() != null ? "Page " + item.pageNumber() : null,
                        null,
                        item.pageNumber(),
                        null,
                        updatedEpoch
                ));
            }
        } catch (Exception ignored) {
            // Unparseable canvas/ink-only PDF annotation JSON has no searchable text
        }
        return docs;
    }

    private void collectPdfAnnotationTexts(JsonNode node, Integer inheritedPage, List<ExtractedPdfNote> out) {
        if (node == null || out.size() >= 500) {
            return;
        }
        if (node.isArray()) {
            for (JsonNode child : node) {
                collectPdfAnnotationTexts(child, inheritedPage, out);
            }
            return;
        }
        if (!node.isObject()) {
            return;
        }

        Integer page = inheritedPage;
        if (node.has("pageIndex") && node.get("pageIndex").isNumber()) {
            page = node.get("pageIndex").asInt() + 1;
        } else if (node.has("pageNumber") && node.get("pageNumber").isNumber()) {
            page = node.get("pageNumber").asInt();
        } else if (node.has("page") && node.get("page").isNumber()) {
            page = node.get("page").asInt();
        }

        String text = firstNonBlank(node, "value", "contents", "text", "note", "comment");
        String quote = firstNonBlank(node, "selectedText", "quote", "highlightedText");
        if ((text != null && !text.isBlank()) || (quote != null && !quote.isBlank())) {
            out.add(new ExtractedPdfNote(quote, text, page));
        }

        for (String childField : List.of("annotations", "objects", "comments", "items", "pages")) {
            if (node.has(childField)) {
                collectPdfAnnotationTexts(node.get(childField), page, out);
            }
        }
    }

    private static String firstNonBlank(JsonNode obj, String... keys) {
        for (String k : keys) {
            JsonNode v = obj.get(k);
            if (v != null && v.isTextual() && !v.asText().isBlank()) {
                return v.asText().trim();
            }
        }
        return null;
    }

    private Map<String, Object> buildNoteDoc(
            String docId,
            String sourceType,
            Long sourceEntityId,
            Long sourceVersion,
            Long userId,
            BookEntity book,
            String rawSelectedText,
            String rawNote,
            String chapterTitle,
            String cfi,
            Integer pageNumber,
            String color,
            long updatedAtEpoch
    ) {
        BookMetadataEntity m = book.getMetadata();
        String bookTitle = m != null && m.getTitle() != null ? ArabicSearchNormalizer.normalizeDisplay(m.getTitle()) : "";
        String selectedDisplay = ArabicSearchNormalizer.normalizeDisplay(rawSelectedText);
        String noteDisplay = ArabicSearchNormalizer.normalizeDisplay(rawNote);
        BookFileEntity primary = book.getPrimaryBookFile();

        Map<String, Object> doc = lexicalDocument(docId);
        doc.put("sourceType", sourceType);
        doc.put("sourceEntityId", sourceEntityId);
        doc.put("sourceVersion", sourceVersion);
        doc.put("userId", userId);
        doc.put("bookId", book.getId());
        doc.put("libraryId", book.getLibrary().getId());
        doc.put("bookTitle", bookTitle);
        doc.put("primaryBookType", primary != null ? primary.getBookType().name() : null);
        doc.put("coverUpdatedOn", book.getBookCoverHash());
        doc.put("selectedText", selectedDisplay.isEmpty() ? null : selectedDisplay);
        doc.put("selectedTextStandard", selectedDisplay.isEmpty() ? null : ArabicSearchNormalizer.normalizeStandard(selectedDisplay));
        doc.put("selectedTextLoose", selectedDisplay.isEmpty() ? null : ArabicSearchNormalizer.normalizeLoose(selectedDisplay));
        doc.put("note", noteDisplay.isEmpty() ? null : noteDisplay);
        doc.put("noteStandard", noteDisplay.isEmpty() ? null : ArabicSearchNormalizer.normalizeStandard(noteDisplay));
        doc.put("noteLoose", noteDisplay.isEmpty() ? null : ArabicSearchNormalizer.normalizeLoose(noteDisplay));
        doc.put("chapterTitle", chapterTitle != null ? ArabicSearchNormalizer.normalizeDisplay(chapterTitle) : null);
        doc.put("cfi", cfi);
        doc.put("pageNumber", pageNumber);
        doc.put("color", color);
        doc.put("updatedAtEpoch", updatedAtEpoch);
        doc.put("categoriesLower", toLowerList(extractCategories(m)));
        doc.put("tagsLower", toLowerList(extractTags(m)));
        doc.put("moodsLower", toLowerList(extractMoods(m)));
        applyRestrictionMetadata(doc, m);
        return doc;
    }

    public static int computeFormatRank(BookEntity book, BookFileEntity file) {
        if (book.getLibrary() != null
                && book.getLibrary().getFormatPriority() != null
                && !book.getLibrary().getFormatPriority().isEmpty()) {
            List<BookFileType> priority = book.getLibrary().getFormatPriority();
            int idx = priority.indexOf(file.getBookType());
            if (idx >= 0) {
                return (priority.size() - idx) * 10;
            }
        }
        return switch (file.getBookType()) {
            case EPUB -> 20;
            case PDF -> 10;
            default -> 5;
        };
    }

    private static void applyRestrictionMetadata(Map<String, Object> doc, BookMetadataEntity m) {
        Integer age = m != null && m.getAgeRating() != null ? m.getAgeRating().intValue() : null;
        doc.put("ageRating", age != null ? age : -1);
        doc.put("hasAgeRating", age != null);
        doc.put("contentRatingLower", m != null && m.getContentRating() != null && !m.getContentRating().isBlank()
                ? m.getContentRating().trim().toLowerCase()
                : null);
    }

    private static List<String> extractAuthors(BookMetadataEntity m) {
        if (m == null || m.getAuthors() == null) return List.of();
        return m.getAuthors().stream()
                .map(AuthorEntity::getName)
                .filter(Objects::nonNull)
                .map(ArabicSearchNormalizer::normalizeDisplay)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    private static List<String> extractCategories(BookMetadataEntity m) {
        if (m == null || m.getCategories() == null) return List.of();
        return m.getCategories().stream()
                .map(CategoryEntity::getName)
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    private static List<String> extractTags(BookMetadataEntity m) {
        if (m == null || m.getTags() == null) return List.of();
        return m.getTags().stream()
                .map(TagEntity::getName)
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    private static List<String> extractMoods(BookMetadataEntity m) {
        if (m == null || m.getMoods() == null) return List.of();
        return m.getMoods().stream()
                .map(MoodEntity::getName)
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    private static List<String> toLowerList(List<String> items) {
        return items.stream().map(String::toLowerCase).toList();
    }

    public static String bookDocId(Long bookId) {
        return "book_" + bookId;
    }

    public static String passageDocId(Long bookFileId, int seq) {
        return "passage_" + bookFileId + "_" + seq;
    }

    public static String noteDocId(SearchAggregateType type, String idSuffix) {
        return "note_" + type.name() + "_" + idSuffix;
    }

    private record ExtractedPdfNote(String selectedText, String comment, Integer pageNumber) {
    }
}
