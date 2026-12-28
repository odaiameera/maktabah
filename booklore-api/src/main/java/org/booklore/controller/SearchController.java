package org.booklore.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.booklore.config.security.annotation.CheckBookAccess;
import org.booklore.model.dto.search.SearchAdminStatusResponse;
import org.booklore.model.dto.search.SearchMode;
import org.booklore.model.dto.search.UnifiedSearchRequest;
import org.booklore.model.dto.search.UnifiedSearchResponse;
import org.booklore.service.search.UnifiedSearchService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/search")
@RequiredArgsConstructor
@Tag(name = "Unified Search", description = "Maktabah federated lexical and hybrid (Ollama + Meilisearch) search")
public class SearchController {

    private final UnifiedSearchService unifiedSearchService;

    @Operation(summary = "Federated search across books, full-text passages, and user notes")
    @PostMapping
    public ResponseEntity<UnifiedSearchResponse> search(@RequestBody UnifiedSearchRequest request) {
        return ResponseEntity.ok(unifiedSearchService.search(request));
    }

    @Operation(summary = "Search passages and notes inside a single book or specific book file edition")
    @CheckBookAccess(bookIdParam = "bookId")
    @GetMapping("/books/{bookId}")
    public ResponseEntity<UnifiedSearchResponse> searchInsideBook(
            @PathVariable Long bookId,
            @RequestParam("q") String query,
            @RequestParam(value = "fileId", required = false) Long fileId,
            @RequestParam(value = "mode", defaultValue = "LEXICAL") SearchMode mode,
            @RequestParam(value = "limit", defaultValue = "25") int limit
    ) {
        UnifiedSearchRequest req = UnifiedSearchRequest.builder()
                .query(query)
                .mode(mode)
                .bookId(bookId)
                .bookFileId(fileId)
                .limit(limit)
                .includeBooks(false)
                .includePassages(true)
                .includeNotes(true)
                .build();
        return ResponseEntity.ok(unifiedSearchService.search(req));
    }

    @Operation(summary = "Get search subsystem health and indexing progress")
    @PreAuthorize("@securityUtil.isAdmin()")
    @GetMapping("/admin/status")
    public ResponseEntity<SearchAdminStatusResponse> getAdminStatus() {
        return ResponseEntity.ok(unifiedSearchService.getAdminStatus());
    }

    @Operation(summary = "Trigger background reconciliation or full reindex")
    @PreAuthorize("@securityUtil.isAdmin()")
    @PostMapping("/admin/reindex")
    public ResponseEntity<Map<String, Object>> triggerReindex(
            @RequestParam(value = "full", defaultValue = "false") boolean full
    ) {
        int queued = unifiedSearchService.triggerReindex(full);
        return ResponseEntity.ok(Map.of("queuedItems", queued, "fullReindex", full));
    }
}
