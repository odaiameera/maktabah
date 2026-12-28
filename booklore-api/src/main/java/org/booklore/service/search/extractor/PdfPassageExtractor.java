package org.booklore.service.search.extractor;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.RandomAccessReadBufferedFile;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode;
import org.apache.pdfbox.text.PDFTextStripper;
import org.booklore.service.search.text.ArabicSearchNormalizer;
import org.booklore.service.search.text.PassageChunk;
import org.booklore.service.search.text.SlidingWindowChunker;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

@Slf4j
@Component
@RequiredArgsConstructor
public class PdfPassageExtractor {

    private static final int HEARTBEAT_PAGE_INTERVAL = 50;
    private static final int MIN_TEXT_CHARS_FOR_NON_SCANNED = 80;

    private final SlidingWindowChunker chunker;

    public record ExtractionResult(
            List<PassageChunk> chunks,
            int pageCount,
            boolean scannedPdf
    ) {
    }

    public ExtractionResult extract(Path pdfPath, int maxTokens, int overlapTokens, Runnable heartbeatCallback) throws IOException {
        try (RandomAccessReadBufferedFile raf = new RandomAccessReadBufferedFile(pdfPath.toFile());
             PDDocument document = Loader.loadPDF(raf)) {

            int totalPages = document.getNumberOfPages();
            if (totalPages == 0) {
                return new ExtractionResult(List.of(), 0, false);
            }

            NavigableMap<Integer, String> outlineByStartPage = extractOutlineByPage(document);
            PDFTextStripper stripper = new PDFTextStripper();
            // Position sorting fixes visual-order RTL Arabic columns and multi-column layouts
            stripper.setSortByPosition(true);

            List<SlidingWindowChunker.SourceBlock> pageBlocks = new ArrayList<>(totalPages);
            long totalMeaningfulChars = 0;

            for (int page = 1; page <= totalPages; page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String pageText = stripper.getText(document);
                String cleaned = ArabicSearchNormalizer.normalizeDisplay(pageText);

                if (!cleaned.isEmpty()) {
                    totalMeaningfulChars += countNonWhitespace(cleaned);
                    Map.Entry<Integer, String> chapterEntry = outlineByStartPage.floorEntry(page);
                    String chapterTitle = chapterEntry != null ? chapterEntry.getValue() : null;
                    pageBlocks.add(new SlidingWindowChunker.SourceBlock(
                            cleaned,
                            page,
                            null,
                            null,
                            chapterTitle
                    ));
                }

                if (heartbeatCallback != null && page % HEARTBEAT_PAGE_INTERVAL == 0) {
                    heartbeatCallback.run();
                }
            }

            if (totalMeaningfulChars < MIN_TEXT_CHARS_FOR_NON_SCANNED) {
                log.info("PDF '{}' ({} pages) yielded only {} chars — classifying as scanned/image-only PDF",
                        pdfPath.getFileName(), totalPages, totalMeaningfulChars);
                return new ExtractionResult(List.of(), totalPages, true);
            }

            List<PassageChunk> chunks = chunker.chunkBlocks(pageBlocks, maxTokens, overlapTokens);
            return new ExtractionResult(chunks, totalPages, false);
        }
    }

    private static int countNonWhitespace(String s) {
        int count = 0;
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isWhitespace(s.charAt(i))) {
                count++;
            }
        }
        return count;
    }

    private static NavigableMap<Integer, String> extractOutlineByPage(PDDocument doc) {
        NavigableMap<Integer, String> map = new TreeMap<>();
        try {
            PDDocumentOutline outline = doc.getDocumentCatalog().getDocumentOutline();
            if (outline != null) {
                collectOutlineItems(doc, outline, map, 0);
            }
        } catch (Exception e) {
            log.debug("Failed to parse PDF outline bookmarks: {}", e.getMessage());
        }
        return map;
    }

    private static void collectOutlineItems(PDDocument doc, PDOutlineNode node, NavigableMap<Integer, String> out, int depth) {
        if (depth > 8) {
            return;
        }
        PDOutlineItem current = node.getFirstChild();
        while (current != null) {
            try {
                String title = current.getTitle();
                PDPage targetPage = current.findDestinationPage(doc);
                if (targetPage == null && current.getDestination() instanceof PDPageDestination pageDest) {
                    int pageNum = pageDest.retrievePageNumber();
                    if (pageNum >= 0) {
                        out.putIfAbsent(pageNum + 1, cleanTitle(title));
                    }
                } else if (targetPage != null) {
                    int idx = doc.getPages().indexOf(targetPage);
                    if (idx >= 0 && title != null && !title.isBlank()) {
                        out.putIfAbsent(idx + 1, cleanTitle(title));
                    }
                }
            } catch (Exception ignored) {
                // Skip malformed bookmark entry without aborting extraction
            }
            collectOutlineItems(doc, current, out, depth + 1);
            current = current.getNextSibling();
        }
    }

    private static String cleanTitle(String title) {
        String norm = ArabicSearchNormalizer.normalizeDisplay(title);
        return norm.length() > 300 ? norm.substring(0, 300) : norm;
    }
}
