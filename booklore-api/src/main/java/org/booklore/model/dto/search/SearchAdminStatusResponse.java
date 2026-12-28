package org.booklore.model.dto.search;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SearchAdminStatusResponse {
    private boolean searchEnabled;
    private boolean workerEnabled;
    private boolean hybridEnabled;
    private boolean meilisearchHealthy;
    private boolean ollamaReachable;
    private boolean ollamaModelInstalled;
    private String ollamaModel;
    private String ollamaMessage;
    private int vectorDimensions;
    private long indexedBooksCount;
    private long indexedPassagesCount;
    private long indexedNotesCount;
    private long booksPendingLexical;
    private long booksPendingVector;
    private long booksReady;
    private long booksFailed;
    private long filesPendingLexical;
    private long filesPendingVector;
    private long filesReady;
    private long filesSkippedScannedPdf;
    private long filesFailed;
    private long outboxPending;
    private long outboxFailed;
}
