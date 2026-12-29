package org.booklore.model.dto.study;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StudyCapabilitiesResponse {
    private boolean relatedPassagesAvailable;
    private boolean aiTutorAvailable;
    private String activeChatModel;
    private List<String> availableChatModels;
    private String hintMessage;
}
