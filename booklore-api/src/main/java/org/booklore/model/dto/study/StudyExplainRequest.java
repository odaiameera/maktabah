package org.booklore.model.dto.study;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StudyExplainRequest {
    private Long bookId;
    private StudyActionType action;
    private String selectedText;
    private String chapterTitle;
    private String targetLanguage;
    private String preferredModel;
}
