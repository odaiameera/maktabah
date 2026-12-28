package org.booklore.service.search.text;

import lombok.Builder;

@Builder
public record PassageChunk(
        int sequenceIndex,
        Integer pageNumber,
        Integer spineIndex,
        String spineHref,
        String chapterTitle,
        String snippetAnchor,
        String text,
        String textStandard,
        String textLoose,
        int tokenCount
) {
}
