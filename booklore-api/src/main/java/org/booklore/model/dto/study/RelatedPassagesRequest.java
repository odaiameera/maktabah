package org.booklore.model.dto.study;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RelatedPassagesRequest {
    private Long currentBookId;
    private String text;
    @Builder.Default
    private int limit = 6;
}
