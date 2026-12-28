package org.booklore.service.search.extractor;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitWidthDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;
import org.booklore.service.search.text.PassageChunk;
import org.booklore.service.search.text.SentencePieceTokenCounter;
import org.booklore.service.search.text.SlidingWindowChunker;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

class PdfAndEpubExtractorTest {

    private static PdfPassageExtractor pdfExtractor;
    private static EpubPassageExtractor epubExtractor;

    @BeforeAll
    static void setUp() {
        SlidingWindowChunker chunker = new SlidingWindowChunker(new SentencePieceTokenCounter());
        pdfExtractor = new PdfPassageExtractor(chunker);
        epubExtractor = new EpubPassageExtractor(chunker);
    }

    @Test
    void extractsPdfPagesAndResolvesOutlineBookmarks(@TempDir Path tempDir) throws IOException {
        Path pdfFile = tempDir.resolve("sample.pdf");
        try (PDDocument doc = new PDDocument()) {
            PDPage p1 = new PDPage();
            PDPage p2 = new PDPage();
            doc.addPage(p1);
            doc.addPage(p2);

            PDDocumentOutline outline = new PDDocumentOutline();
            doc.getDocumentCatalog().setDocumentOutline(outline);

            PDOutlineItem ch1 = new PDOutlineItem();
            ch1.setTitle("Chapter 1: Foundations of Maktabah");
            PDPageFitWidthDestination dest1 = new PDPageFitWidthDestination();
            dest1.setPage(p1);
            ch1.setDestination(dest1);
            outline.addLast(ch1);

            PDOutlineItem ch2 = new PDOutlineItem();
            ch2.setTitle("Chapter 2: Knowledge Retrieval");
            PDPageFitWidthDestination dest2 = new PDPageFitWidthDestination();
            dest2.setPage(p2);
            ch2.setDestination(dest2);
            outline.addLast(ch2);

            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            try (PDPageContentStream cs1 = new PDPageContentStream(doc, p1)) {
                cs1.beginText();
                cs1.setFont(font, 12);
                cs1.newLineAtOffset(50, 700);
                cs1.showText("Libraries preserve human memory across centuries and languages in carefully curated collections.");
                cs1.endText();
            }
            try (PDPageContentStream cs2 = new PDPageContentStream(doc, p2)) {
                cs2.beginText();
                cs2.setFont(font, 12);
                cs2.newLineAtOffset(50, 700);
                cs2.showText("Hybrid retrieval combines lexical exactness with semantic embeddings for deep passage discovery.");
                cs2.endText();
            }
            doc.save(pdfFile.toFile());
        }

        AtomicInteger heartbeats = new AtomicInteger();
        PdfPassageExtractor.ExtractionResult result = pdfExtractor.extract(pdfFile, 360, 40, heartbeats::incrementAndGet);

        assertThat(result.scannedPdf()).isFalse();
        assertThat(result.pageCount()).isEqualTo(2);
        assertThat(result.chunks()).hasSize(2);
        assertThat(result.chunks().get(0).pageNumber()).isEqualTo(1);
        assertThat(result.chunks().get(0).chapterTitle()).isEqualTo("Chapter 1: Foundations of Maktabah");
        assertThat(result.chunks().get(1).pageNumber()).isEqualTo(2);
        assertThat(result.chunks().get(1).chapterTitle()).isEqualTo("Chapter 2: Knowledge Retrieval");
    }

    @Test
    void detectsScannedImageOnlyPdfCleanly(@TempDir Path tempDir) throws IOException {
        Path scannedPdf = tempDir.resolve("scanned.pdf");
        try (PDDocument doc = new PDDocument()) {
            doc.addPage(new PDPage());
            doc.addPage(new PDPage());
            doc.addPage(new PDPage());
            doc.save(scannedPdf.toFile());
        }

        PdfPassageExtractor.ExtractionResult result = pdfExtractor.extract(scannedPdf, 360, 40, null);
        assertThat(result.scannedPdf()).isTrue();
        assertThat(result.chunks()).isEmpty();
    }

    @Test
    void extractsEpubSpineInOrderWithArabicAndEnglishTocChapters(@TempDir Path tempDir) throws IOException {
        Path epubFile = tempDir.resolve("bilingual.epub");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(epubFile), StandardCharsets.UTF_8)) {
            writeZipEntry(zos, "META-INF/container.xml", """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                      <rootfiles>
                        <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                      </rootfiles>
                    </container>
                    """);
            writeZipEntry(zos, "OEBPS/content.opf", """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                      <manifest>
                        <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                        <item id="c1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/>
                        <item id="c2" href="text/ch2.xhtml" media-type="application/xhtml+xml"/>
                      </manifest>
                      <spine>
                        <itemref idref="c1"/>
                        <itemref idref="c2"/>
                      </spine>
                    </package>
                    """);
            writeZipEntry(zos, "OEBPS/nav.xhtml", """
                    <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                      <body>
                        <nav epub:type="toc">
                          <ol>
                            <li><a href="text/ch1.xhtml">الباب الأول: في فضل العلم</a></li>
                            <li><a href="text/ch2.xhtml">Chapter Two: The Architecture of Books</a></li>
                          </ol>
                        </nav>
                      </body>
                    </html>
                    """);
            writeZipEntry(zos, "OEBPS/text/ch1.xhtml", """
                    <html xmlns="http://www.w3.org/1999/xhtml">
                      <body>
                        <h1>الباب الأول</h1>
                        <p>إنَّ المَكْتَبَةَ خِزَانَةُ العُلُومِ وَمَوْئِلُ الحِكْمَةِ عبر العصور.</p>
                      </body>
                    </html>
                    """);
            writeZipEntry(zos, "OEBPS/text/ch2.xhtml", """
                    <html xmlns="http://www.w3.org/1999/xhtml">
                      <body>
                        <p>Every great library organizes passages so readers can leap straight to the source.</p>
                      </body>
                    </html>
                    """);
        }

        List<PassageChunk> chunks = epubExtractor.extract(epubFile, 360, 40, null);
        assertThat(chunks).hasSize(2);

        PassageChunk arabicChunk = chunks.get(0);
        assertThat(arabicChunk.spineIndex()).isEqualTo(0);
        assertThat(arabicChunk.spineHref()).isEqualTo("text/ch1.xhtml");
        assertThat(arabicChunk.chapterTitle()).isEqualTo("الباب الأول: في فضل العلم");
        assertThat(arabicChunk.textStandard()).contains("ان المكتبة خزانة العلوم");

        PassageChunk englishChunk = chunks.get(1);
        assertThat(englishChunk.spineIndex()).isEqualTo(1);
        assertThat(englishChunk.spineHref()).isEqualTo("text/ch2.xhtml");
        assertThat(englishChunk.chapterTitle()).isEqualTo("Chapter Two: The Architecture of Books");
    }

    private static void writeZipEntry(ZipOutputStream zos, String name, String content) throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }
}
