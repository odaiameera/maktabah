package org.booklore.service.study;

import jakarta.servlet.http.HttpServletResponse;
import org.booklore.config.security.annotation.CheckBookAccess;
import org.booklore.controller.NarrationController;
import org.booklore.exception.APIException;
import org.booklore.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class RealtimeNarrationTest {
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void readAndExplainAreSeparateStatelessRequestsAndRespectPythonIndentation() {
        String code = "for i in range(3):\n    print(i)";
        var read = json.readTree(RealtimeNarration.request(RealtimeNarration.Mode.READ, code));
        var explain = json.readTree(RealtimeNarration.request(RealtimeNarration.Mode.EXPLAIN, code));
        assertThat(read.path("type").asString()).isEqualTo("response.create");
        var response = read.path("response");
        assertThat(response.path("conversation").asString()).isEqualTo("none");
        assertThat(response.at("/audio/output/format/rate").asInt()).isEqualTo(24000);
        assertThat(response.at("/input/0/content/0/text").asString()).isEqualTo(code);
        assertThat(response.path("instructions").asString()).contains("exactly").doesNotContain(code);
        assertThat(explain.at("/response/instructions").asString()).contains("tutor", "Python").doesNotContain(code);
        assertThat(explain.at("/response/input/0/content/0/text").asString()).isEqualTo(code);
    }

    @Test
    void emitsOnlyAudioAndTheRequestedExplanationNotUpstreamMetadata() throws IOException {
        var out = new ByteArrayOutputStream();
        var stream = new RealtimeNarration.Events(RealtimeNarration.Mode.EXPLAIN, out);
        assertThat(stream.accept("{\"type\":\"session.created\",\"id\":\"not-for-client\"}")).isFalse();
        assertThat(stream.accept("{\"type\":\"response.output_audio.delta\",\"delta\":\"AID/fw==\"}")).isFalse();
        assertThat(out.toString(StandardCharsets.UTF_8)).isEqualTo("{\"audio\":\"AID/fw==\"}\n");
        stream.accept("{\"type\":\"response.output_audio_transcript.delta\",\"delta\":\"Three iterations\"}");
        assertThat(stream.accept("{\"type\":\"response.done\",\"response\":{\"status\":\"completed\"}}")).isTrue();
        assertThat(out.toString(StandardCharsets.UTF_8)).endsWith("{\"text\":\"Three iterations\"}\n{\"done\":true}\n");
    }

    @Test
    void rejectsErrorsEmptyOrIncompleteAudioAndMissingConfiguration() {
        var out = new ByteArrayOutputStream();
        var stream = new RealtimeNarration.Events(RealtimeNarration.Mode.READ, out);
        assertThatThrownBy(() -> stream.accept("{\"type\":\"response.done\",\"response\":{\"status\":\"completed\"}}"))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> stream.accept("{\"type\":\"error\",\"error\":{\"message\":\"private\"}}"))
                .isInstanceOf(IOException.class).hasMessageNotContaining("private");
        assertThatThrownBy(() -> stream.accept("{\"type\":\"response.output_audio.delta\",\"delta\":\"Ag==\"}"))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> stream.accept("{\"type\":\"response.done\",\"response\":{\"status\":\"incomplete\"}}"))
                .isInstanceOf(IOException.class);
        assertThat(out.size()).isZero();
        assertThatThrownBy(() -> new RealtimeNarration("").stream(RealtimeNarration.Mode.READ, "Hello", out))
                .isInstanceOf(APIException.class).hasMessageContaining("not configured");
    }

    @Test
    void paidRequestsRequireAnAdminAndBookAccessAndBoundInput() throws Exception {
        var method = NarrationController.class.getMethod("narrate", Long.class,
                NarrationController.Passage.class, HttpServletResponse.class);
        assertThat(method.getAnnotation(PreAuthorize.class).value())
                .isEqualTo("@securityUtil.isAdmin()");
        assertThat(method.getAnnotation(CheckBookAccess.class).bookIdParam())
                .isEqualTo("bookId");
        var service = new RealtimeNarration("test-only");
        for (String invalid : List.of("  ", "x".repeat(1001))) {
            assertThatThrownBy(() -> service.stream(RealtimeNarration.Mode.READ, invalid, new ByteArrayOutputStream()))
                    .isInstanceOf(APIException.class).hasMessageContaining("passage");
        }
        assertThatThrownBy(() -> service.stream(RealtimeNarration.Mode.EXPLAIN, "x".repeat(4001), new ByteArrayOutputStream()))
                .isInstanceOf(APIException.class).hasMessageContaining("passage");
    }

    @Test
    void returnsOrdinaryHttpErrorsBeforeStartingAStream() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new NarrationController(new RealtimeNarration("")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        var url = "/api/v1/study/books/9/narration";
        mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"READ\",\"text\":\"Hello\"}"))
                .andExpect(status().isServiceUnavailable());
        mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"EXPLAIN\",\"text\":\" \"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void readModeNeverForwardsTranscriptAndRejectsAnIncompleteResponseEvenAfterAudio() throws IOException {
        var out = new ByteArrayOutputStream();
        var stream = new RealtimeNarration.Events(RealtimeNarration.Mode.READ, out);
        stream.accept("{\"type\":\"response.output_audio_transcript.delta\",\"delta\":\"private\"}");
        assertThat(out.size()).isZero();
        stream.accept("{\"type\":\"response.output_audio.delta\",\"delta\":\"AID/fw==\"}");
        assertThatThrownBy(() -> stream.accept("{\"type\":\"response.done\",\"response\":{\"status\":\"incomplete\"}}"))
                .isInstanceOf(IOException.class);
        assertThat(out.toString(StandardCharsets.UTF_8)).doesNotContain("done");
    }
}
