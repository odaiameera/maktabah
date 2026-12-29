package org.booklore.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.booklore.config.security.annotation.CheckBookAccess;
import org.booklore.model.dto.search.UnifiedSearchResponse;
import org.booklore.model.dto.study.*;
import org.booklore.service.study.StudyCompanionService;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;

@RestController
@RequestMapping("/api/v1/study")
@RequiredArgsConstructor
@Tag(name = "Study Companion", description = "Maktabah active-learning, cross-book connections, AI tutor, and Markdown study export")
public class StudyCompanionController {

    private final StudyCompanionService studyCompanionService;

    @Operation(summary = "Discover available study companion & local Ollama AI capabilities")
    @GetMapping("/capabilities")
    public ResponseEntity<StudyCapabilitiesResponse> getCapabilities() {
        return ResponseEntity.ok(studyCompanionService.getCapabilities());
    }

    @Operation(summary = "Find conceptually connected passages and personal notes across other books in the library")
    @PostMapping("/related-passages")
    public ResponseEntity<UnifiedSearchResponse> findRelatedPassages(@RequestBody RelatedPassagesRequest request) {
        return ResponseEntity.ok(studyCompanionService.findRelatedAcrossLibrary(request));
    }

    @Operation(summary = "Explain, translate, summarize, or generate study flashcards for a passage via local Ollama")
    @PostMapping("/explain")
    public ResponseEntity<StudyExplainResponse> runStudyAction(@RequestBody StudyExplainRequest request) {
        return ResponseEntity.ok(studyCompanionService.runStudyAction(request));
    }

    @Operation(summary = "Export a book's highlights and margin notes as an Obsidian-compatible Markdown study guide")
    @CheckBookAccess(bookIdParam = "bookId")
    @GetMapping("/books/{bookId}/export.md")
    public ResponseEntity<byte[]> exportBookStudyGuide(@PathVariable Long bookId) {
        String markdown = studyCompanionService.exportBookStudyMarkdown(bookId);
        byte[] bytes = markdown.getBytes(StandardCharsets.UTF_8);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType("text", "markdown", StandardCharsets.UTF_8));
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename("maktabah-book-" + bookId + "-study-notes.md", StandardCharsets.UTF_8)
                .build());
        return ResponseEntity.ok()
                .headers(headers)
                .body(bytes);
    }
}
