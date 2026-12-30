package org.booklore.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.booklore.config.security.annotation.CheckBookAccess;
import org.booklore.config.security.service.AuthenticationService;
import org.booklore.exception.ApiError;
import org.booklore.model.enums.BookFileType;
import org.booklore.repository.BookFileRepository;
import org.booklore.repository.PdfListeningRepository;
import org.booklore.repository.PdfListeningRepository.Position;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/study/books/{bookId}/files/{fileId}/listening-position")
@RequiredArgsConstructor
public class PdfListeningController {
    private final AuthenticationService authentication;
    private final BookFileRepository files;
    private final PdfListeningRepository positions;

    @GetMapping
    @CheckBookAccess(bookIdParam = "bookId")
    public ResponseEntity<Position> read(@PathVariable Long bookId, @PathVariable Long fileId,
                                         @RequestParam Long viewer) {
        var saved = positions.find(owner(bookId, fileId, viewer), fileId);
        return ResponseEntity.status(saved.isPresent() ? 200 : 204).cacheControl(CacheControl.noStore())
                .body(saved.orElse(null));
    }

    @PutMapping
    @CheckBookAccess(bookIdParam = "bookId")
    public ResponseEntity<Void> save(@PathVariable Long bookId, @PathVariable Long fileId,
                                     @RequestParam Long viewer, @Valid @RequestBody Position position) {
        boolean saved = positions.save(owner(bookId, fileId, viewer), fileId, position);
        return ResponseEntity.status(saved ? 204 : 409).build();
    }

    private Long owner(Long bookId, Long fileId, Long viewer) {
        // The submitted id is an assertion, never a selector. Reject requests from a previous login.
        Long user = authentication.getAuthenticatedUser().getId();
        if (!user.equals(viewer)) {
            throw ApiError.FORBIDDEN.createException("Reader session changed");
        }
        if (!files.existsByIdAndBookIdAndBookType(fileId, bookId, BookFileType.PDF)) {
            throw ApiError.GENERIC_NOT_FOUND.createException("PDF file not found");
        }
        return user;
    }
}
