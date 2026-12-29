package org.booklore.model.dto.study;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StudyExplainResponse {
    private StudyActionType action;
    private String model;
    private String markdownContent;
    private long processingTimeMs;
}
