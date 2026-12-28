package org.booklore.service.search.text;

import org.booklore.service.search.client.OllamaEmbeddingClient;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class SentencePieceAndChunkerTest {

    private static SentencePieceTokenCounter tokenCounter;
    private static SlidingWindowChunker chunker;

    @BeforeAll
    static void setUp() {
        tokenCounter = new SentencePieceTokenCounter();
        chunker = new SlidingWindowChunker(tokenCounter);
    }

    @Test
    void loadsBundledNomicV2MoeSentencePieceVocabulary() {
        assertThat(tokenCounter.isExactVocabLoaded()).isTrue();

        int enTokens = tokenCounter.countTokens("The Muqaddimah of Ibn Khaldun explores civilization and history.");
        int arTokens = tokenCounter.countTokens("المقدمة لابن خلدون في علم العمران البشري والتاريخ.");

        assertThat(enTokens).isBetween(8, 30);
        assertThat(arTokens).isBetween(6, 35);
    }

    @Test
    void customResourceFallbackDoesNotAffectBundledVocabulary() {
        var fallback = new SentencePieceTokenCounter("/search/missing-vocabulary.tsv.gz");
        assertThat(fallback.isExactVocabLoaded()).isFalse();
        assertThat(fallback.countTokens("A short chapter")).isPositive();
        var another = new SentencePieceTokenCounter();
        assertThat(another.isExactVocabLoaded()).isTrue();
        assertThat(another.tokenizePieces("A short chapter")).isEqualTo(tokenCounter.tokenizePieces("A short chapter"));
    }

    @Test
    void chunksHeavilyVocalizedClassicalArabicStrictlyWithin512TokenCeiling() {
        String vocalizedSentence = "اعْلَمْ أَنَّ فَنَّ التَّارِيخِ فَنٌّ عَزِيزُ الْمَذْهَبِ شَرِيفُ الْغَايَةِ، "
                + "إِذْ هُوَ يُوقِفُنَا عَلَى أَحْوَالِ الْمَاضِينَ مِنَ الْأُمَمِ فِي أَخْلَاقِهِمْ، "
                + "وَالْأَنْبِيَاءِ فِي سِيَرِهِمْ، وَالْمُلُوكِ فِي دُوَلِهِمْ وَسِيَاسَتِهِمْ؛ ";
        // Build a long ~3,500-char vocalized classical passage without Latin periods
        String longClassicalPage = vocalizedSentence.repeat(20);

        List<PassageChunk> chunks = chunker.chunkBlocks(
                List.of(new SlidingWindowChunker.SourceBlock(longClassicalPage, 42, null, null, "فصل في فضل علم التاريخ")),
                360,
                40
        );

        assertThat(chunks).hasSizeGreaterThan(1);
        for (PassageChunk chunk : chunks) {
            assertThat(chunk.pageNumber()).isEqualTo(42);
            assertThat(chunk.chapterTitle()).isEqualTo("فصل في فضل علم التاريخ");
            assertThat(chunk.tokenCount()).isLessThanOrEqualTo(360);
            // Total model input including mandatory prefix + header + BOS/EOS must stay safely below 512
            int fullModelTokens = tokenCounter.countModelInputTokens(
                    OllamaEmbeddingClient.DOCUMENT_PREFIX + "المقدمة | فصل في فضل علم التاريخ: ",
                    chunk.text()
            );
            assertThat(fullModelTokens).isLessThan(512);
        }
    }

    @Test
    void slicesMatryoshka768VectorTo256UnitNormalizedFloat32() {
        float[] raw768 = new float[768];
        for (int i = 0; i < 768; i++) {
            raw768[i] = (i % 7) - 3.0f;
        }
        float[] sliced256 = OllamaEmbeddingClient.sliceAndL2Normalize(raw768, 256);

        assertThat(sliced256).hasSize(256);
        double normSq = 0.0;
        for (float v : sliced256) {
            normSq += (double) v * v;
        }
        assertThat(Math.sqrt(normSq)).isCloseTo(1.0, within(1e-5));
    }
}
