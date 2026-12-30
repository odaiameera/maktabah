package org.booklore.controller;

import org.booklore.config.security.annotation.CheckBookAccess;
import org.booklore.config.security.service.AuthenticationService;
import org.booklore.exception.APIException;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.enums.BookFileType;
import org.booklore.repository.BookFileRepository;
import org.booklore.repository.PdfListeningRepository;
import org.junit.jupiter.api.Test;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PdfListeningControllerTest {
    @Test
    void requiresAccessToTheOwningBookAndUsesTheAuthenticatedAccount() throws Exception {
        var auth = mock(AuthenticationService.class);
        var user = mock(BookLoreUser.class);
        when(user.getId()).thenReturn(7L);
        when(auth.getAuthenticatedUser()).thenReturn(user);
        var files = mock(BookFileRepository.class);
        var repo = mock(PdfListeningRepository.class);
        var api = new PdfListeningController(auth, files, repo);
        var point = new PdfListeningRepository.Position(11, 1, 0, "1234aaaa", false, 0);
        assertEquals("bookId", PdfListeningController.class.getMethod("read", Long.class, Long.class, Long.class)
                .getAnnotation(CheckBookAccess.class).bookIdParam());
        assertEquals("bookId", PdfListeningController.class.getMethod("save", Long.class, Long.class, Long.class, PdfListeningRepository.Position.class)
                .getAnnotation(CheckBookAccess.class).bookIdParam());
        assertThrows(APIException.class, () -> api.read(5L, 6L, 7L));
        assertThrows(APIException.class, () -> api.save(5L, 6L, 7L, point));
        verifyNoInteractions(repo);
        when(files.existsByIdAndBookIdAndBookType(6L, 5L, BookFileType.PDF)).thenReturn(true);
        assertThrows(APIException.class, () -> api.read(5L, 6L, 99L));
        assertThrows(APIException.class, () -> api.save(5L, 6L, 99L, point));
        verifyNoInteractions(repo);
        when(repo.find(7L, 6L)).thenReturn(Optional.empty());
        assertEquals(204, api.read(5L, 6L, 7L).getStatusCode().value());
        when(repo.save(7L, 6L, point)).thenReturn(true, false);
        assertEquals(204, api.save(5L, 6L, 7L, point).getStatusCode().value());
        assertEquals(409, api.save(5L, 6L, 7L, point).getStatusCode().value());
    }
}
