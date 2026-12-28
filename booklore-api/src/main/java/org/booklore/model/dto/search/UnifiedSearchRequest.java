package org.booklore.model.dto.search;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Set;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UnifiedSearchRequest {
    private String query;
    @Builder.Default
    private SearchMode mode = SearchMode.LEXICAL;
    private Long bookId;
    private Long bookFileId;
    private Set<Long> libraryIds;
    private List<String> bookTypes;
    private String language;
    @Builder.Default
    private int limit = 10;
    @Builder.Default
    private boolean includeBooks = true;
    @Builder.Default
    private boolean includePassages = true;
    @Builder.Default
    private boolean includeNotes = true;
}
