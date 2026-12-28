package org.booklore.model.dto.search;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UnifiedSearchResponse {
    private String query;
    private SearchMode effectiveMode;
    private boolean searchEnabled;
    private boolean meilisearchAvailable;
    private boolean hybridAvailable;
    private long processingTimeMs;
    private List<BookSearchHit> books;
    private List<PassageSearchHit> passages;
    private List<NoteSearchHit> notes;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class BookSearchHit {
        private Long bookId;
        private Long libraryId;
        private String title;
        private String highlightedTitle;
        private String subtitle;
        private String seriesName;
        private Float seriesNumber;
        private List<String> authors;
        private List<String> categories;
        private List<String> bookTypes;
        private Integer publishedYear;
        private String language;
        private String coverUpdatedOn;
        private String highlightedDescription;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PassageSearchHit {
        private String id;
        private Long bookId;
        private Long bookFileId;
        private Long libraryId;
        private String bookType;
        private boolean primaryFormat;
        private String bookTitle;
        private List<String> authors;
        private String coverUpdatedOn;
        private String chapterTitle;
        private Integer pageNumber;
        private Integer spineIndex;
        private String spineHref;
        private String snippetAnchor;
        private String highlightedSnippet;
        private String deepLink;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class NoteSearchHit {
        private String id;
        private String sourceType;
        private Long sourceEntityId;
        private Long bookId;
        private Long libraryId;
        private String bookTitle;
        private String primaryBookType;
        private String coverUpdatedOn;
        private String chapterTitle;
        private String cfi;
        private Integer pageNumber;
        private String color;
        private String highlightedNote;
        private String highlightedSelectedText;
        private String deepLink;
    }
}
