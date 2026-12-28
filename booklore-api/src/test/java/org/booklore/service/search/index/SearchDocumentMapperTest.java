package org.booklore.service.search.index;

import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.BookLoreUserEntity;
import org.booklore.model.entity.BookNoteEntity;
import org.booklore.model.entity.LibraryEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.service.search.text.PassageChunk;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.booklore.service.search.index.MeilisearchSchemaInitializer.EMBEDDER_NAME;

class SearchDocumentMapperTest {
    private final ObjectMapper json = new ObjectMapper();
    private final SearchDocumentMapper mapper = new SearchDocumentMapper(json);
    private final BookEntity book = BookEntity.builder()
            .id(1L).library(LibraryEntity.builder().id(2L).build()).build();
    private final BookNoteEntity note = BookNoteEntity.builder()
            .id(3L).book(book).user(BookLoreUserEntity.builder().id(4L).build()).content("Bookmark").build();

    @Test
    void lexicalDocumentsSerializeAnExplicitNullForTheUserProvidedEmbedder() {
        BookFileEntity pdf = BookFileEntity.builder().id(5L).bookType(BookFileType.PDF).build();
        PassageChunk chunk = PassageChunk.builder().text("Test passage").sequenceIndex(1).build();
        var documents = List.of(
                mapper.toBookDocument(book),
                mapper.toPassageDocument(book, pdf, chunk),
                mapper.toLegacyBookNoteDoc(note)
        );

        JsonNode payload = json.readTree(json.writeValueAsString(documents));
        for (JsonNode doc : payload) {
            assertThat(doc.path("_vectors").path(EMBEDDER_NAME).isNull())
                    .as("Missing explicit vector opt-out on %s", doc.path("id")).isTrue();
        }
    }

    @Test
    void inlineNoteEmbeddingReplacesTheOptOutWithoutLosingLexicalFields() {
        var doc = mapper.toLegacyBookNoteDoc(note);
        doc.put("_vectors", Map.of(EMBEDDER_NAME, new float[]{0.6f, 0.8f}));

        JsonNode payload = json.readTree(json.writeValueAsString(doc));
        assertThat(payload.path("_vectors").path(EMBEDDER_NAME).size()).isEqualTo(2);
        assertThat(payload.path("note").asText()).isEqualTo("Bookmark");
    }
}
