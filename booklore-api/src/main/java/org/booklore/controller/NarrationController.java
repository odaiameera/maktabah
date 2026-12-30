package org.booklore.controller;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.booklore.config.security.annotation.CheckBookAccess;
import org.booklore.service.study.RealtimeNarration;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;

@RestController
@RequestMapping("/api/v1/study")
@RequiredArgsConstructor
public class NarrationController {
    private final RealtimeNarration narration;

    public record Passage(@NotNull RealtimeNarration.Mode mode, @NotBlank @Size(max = 4000) String text) {}

    @PostMapping(value = "/books/{bookId}/narration", produces = "application/x-ndjson")
    @PreAuthorize("@securityUtil.isAdmin()")
    @CheckBookAccess(bookIdParam = "bookId")
    public void narrate(@PathVariable Long bookId, @Valid @RequestBody Passage passage,
                        HttpServletResponse response) throws IOException {
        response.setContentType("application/x-ndjson;charset=UTF-8");
        response.setHeader("Cache-Control", "no-store, no-transform");
        response.setHeader("X-Accel-Buffering", "no");
        narration.stream(passage.mode(), passage.text(), response.getOutputStream());
    }
}
