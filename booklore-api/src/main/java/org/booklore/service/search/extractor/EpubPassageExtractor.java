package org.booklore.service.search.extractor;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.booklore.service.search.text.ArabicSearchNormalizer;
import org.booklore.service.search.text.PassageChunk;
import org.booklore.service.search.text.SlidingWindowChunker;
import org.booklore.util.SecureXmlUtils;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.springframework.stereotype.Component;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilder;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor
public class EpubPassageExtractor {

    private static final String CONTAINER_PATH = "META-INF/container.xml";
    private static final int HEARTBEAT_SPINE_INTERVAL = 15;

    private final SlidingWindowChunker chunker;

    public List<PassageChunk> extract(Path epubPath, int maxTokens, int overlapTokens, Runnable heartbeatCallback) throws IOException {
        try (ZipFile zipFile = ZipFile.builder().setPath(epubPath).setCharset(StandardCharsets.UTF_8).get()) {
            String opfPath = resolveOpfPath(zipFile);
            if (opfPath == null) {
                log.warn("EPUB '{}' missing META-INF/container.xml rootfile", epubPath.getFileName());
                return List.of();
            }

            String opfDir = opfPath.contains("/") ? opfPath.substring(0, opfPath.lastIndexOf('/') + 1) : "";
            OpfStructure opf = parseOpf(zipFile, opfPath, opfDir);
            if (opf.spineHrefs().isEmpty()) {
                return List.of();
            }

            Map<String, String> tocTitlesByHref = parseTocTitles(zipFile, opf, opfDir);
            List<SlidingWindowChunker.SourceBlock> blocks = new ArrayList<>(opf.spineHrefs().size());
            String activeChapterTitle = null;

            for (int spineIdx = 0; spineIdx < opf.spineHrefs().size(); spineIdx++) {
                SpineTarget target = opf.spineHrefs().get(spineIdx);
                String cleanHref = stripFragment(target.resolvedZipPath());
                if (tocTitlesByHref.containsKey(cleanHref)) {
                    activeChapterTitle = tocTitlesByHref.get(cleanHref);
                } else if (tocTitlesByHref.containsKey(stripFragment(target.relativeHref()))) {
                    activeChapterTitle = tocTitlesByHref.get(stripFragment(target.relativeHref()));
                }

                ZipArchiveEntry entry = findZipEntry(zipFile, cleanHref);
                if (entry != null) {
                    try (InputStream is = zipFile.getInputStream(entry)) {
                        String xhtml = new String(is.readAllBytes(), StandardCharsets.UTF_8);
                        ExtractedXhtml extracted = extractStructuredText(xhtml);
                        String chapterTitle = activeChapterTitle != null ? activeChapterTitle : extracted.headingTitle();
                        if (!extracted.text().isBlank()) {
                            // Store relative href (matching foliate-js section hrefs) for direct reader navigation
                            blocks.add(new SlidingWindowChunker.SourceBlock(
                                    extracted.text(),
                                    null,
                                    spineIdx,
                                    target.relativeHref(),
                                    chapterTitle
                            ));
                        }
                    } catch (Exception e) {
                        log.debug("Skipping unreadable EPUB spine item '{}' in '{}': {}",
                                cleanHref, epubPath.getFileName(), e.getMessage());
                    }
                }

                if (heartbeatCallback != null && (spineIdx + 1) % HEARTBEAT_SPINE_INTERVAL == 0) {
                    heartbeatCallback.run();
                }
            }

            return chunker.chunkBlocks(blocks, maxTokens, overlapTokens);
        }
    }

    static ExtractedXhtml extractStructuredText(String xhtml) {
        Document doc = Jsoup.parse(xhtml);
        doc.select("script, style, svg, math, nav[epub\\:type=toc], head").remove();

        String heading = null;
        Element firstHeading = doc.selectFirst("h1, h2, h3, title");
        if (firstHeading != null && !firstHeading.text().isBlank()) {
            String h = ArabicSearchNormalizer.normalizeDisplay(firstHeading.text());
            if (!h.isEmpty()) {
                heading = h.length() > 300 ? h.substring(0, 300) : h;
            }
        }

        // Preserve paragraph/sentence breaks across block elements before calling body.text()
        for (Element block : doc.select("p, div, h1, h2, h3, h4, h5, h6, li, blockquote, tr, br, section, article")) {
            block.append("\n");
        }
        String bodyText = doc.body() != null ? doc.body().wholeText() : doc.wholeText();
        return new ExtractedXhtml(bodyText == null ? "" : bodyText.trim(), heading);
    }

    private static String resolveOpfPath(ZipFile zipFile) {
        try {
            ZipArchiveEntry containerEntry = findZipEntry(zipFile, CONTAINER_PATH);
            if (containerEntry == null) {
                return null;
            }
            DocumentBuilder builder = SecureXmlUtils.createSecureDocumentBuilder(true);
            try (InputStream is = zipFile.getInputStream(containerEntry)) {
                org.w3c.dom.Document xml = builder.parse(is);
                NodeList rootfiles = xml.getElementsByTagNameNS("*", "rootfile");
                if (rootfiles.getLength() == 0) {
                    rootfiles = xml.getElementsByTagName("rootfile");
                }
                if (rootfiles.getLength() > 0) {
                    org.w3c.dom.Element el = (org.w3c.dom.Element) rootfiles.item(0);
                    return normalizeZipPath(el.getAttribute("full-path"));
                }
            }
        } catch (Exception e) {
            log.warn("Failed parsing EPUB container.xml: {}", e.getMessage());
        }
        return null;
    }

    private static OpfStructure parseOpf(ZipFile zipFile, String opfPath, String opfDir) {
        Map<String, ManifestEntry> manifestById = new HashMap<>();
        List<SpineTarget> spineTargets = new ArrayList<>();
        String ncxPath = null;
        String navPath = null;

        try {
            ZipArchiveEntry opfEntry = findZipEntry(zipFile, opfPath);
            if (opfEntry == null) {
                return new OpfStructure(List.of(), null, null);
            }
            DocumentBuilder builder = SecureXmlUtils.createSecureDocumentBuilder(true);
            try (InputStream is = zipFile.getInputStream(opfEntry)) {
                org.w3c.dom.Document xml = builder.parse(is);
                NodeList items = xml.getElementsByTagNameNS("*", "item");
                if (items.getLength() == 0) {
                    items = xml.getElementsByTagName("item");
                }
                for (int i = 0; i < items.getLength(); i++) {
                    org.w3c.dom.Element item = (org.w3c.dom.Element) items.item(i);
                    String id = item.getAttribute("id");
                    String href = decodeHref(item.getAttribute("href"));
                    String mediaType = item.getAttribute("media-type");
                    String properties = item.getAttribute("properties");
                    if (id != null && !id.isEmpty() && href != null && !href.isEmpty()) {
                        String resolved = normalizeZipPath(opfDir + href);
                        manifestById.put(id, new ManifestEntry(href, resolved, mediaType));
                        if ("application/x-dtbncx+xml".equalsIgnoreCase(mediaType)) {
                            ncxPath = resolved;
                        }
                        if (properties != null && properties.contains("nav")) {
                            navPath = resolved;
                        }
                    }
                }

                NodeList itemrefs = xml.getElementsByTagNameNS("*", "itemref");
                if (itemrefs.getLength() == 0) {
                    itemrefs = xml.getElementsByTagName("itemref");
                }
                for (int i = 0; i < itemrefs.getLength(); i++) {
                    org.w3c.dom.Element ref = (org.w3c.dom.Element) itemrefs.item(i);
                    if ("no".equalsIgnoreCase(ref.getAttribute("linear"))) {
                        continue;
                    }
                    String idref = ref.getAttribute("idref");
                    ManifestEntry entry = manifestById.get(idref);
                    if (entry != null && isHtmlLike(entry.mediaType(), entry.relativeHref())) {
                        spineTargets.add(new SpineTarget(entry.relativeHref(), entry.resolvedPath()));
                    }
                }
            }
        } catch (Exception e) {
            log.warn("Failed parsing OPF '{}': {}", opfPath, e.getMessage());
        }
        return new OpfStructure(spineTargets, navPath, ncxPath);
    }

    private static Map<String, String> parseTocTitles(ZipFile zipFile, OpfStructure opf, String opfDir) {
        Map<String, String> titles = new LinkedHashMap<>();
        // 1. EPUB 3 Nav XHTML
        if (opf.navPath() != null) {
            ZipArchiveEntry navEntry = findZipEntry(zipFile, opf.navPath());
            if (navEntry != null) {
                String navDir = opf.navPath().contains("/")
                        ? opf.navPath().substring(0, opf.navPath().lastIndexOf('/') + 1)
                        : "";
                try (InputStream is = zipFile.getInputStream(navEntry)) {
                    Document navDoc = Jsoup.parse(new String(is.readAllBytes(), StandardCharsets.UTF_8));
                    for (Element link : navDoc.select("nav a[href]")) {
                        String rawHref = decodeHref(link.attr("href"));
                        String label = ArabicSearchNormalizer.normalizeDisplay(link.text());
                        if (!rawHref.isBlank() && !label.isBlank()) {
                            String resolved = normalizeZipPath(navDir + stripFragment(rawHref));
                            titles.putIfAbsent(resolved, truncateTitle(label));
                            titles.putIfAbsent(stripFragment(rawHref), truncateTitle(label));
                        }
                    }
                } catch (Exception e) {
                    log.debug("Could not parse EPUB3 nav TOC: {}", e.getMessage());
                }
            }
        }

        // 2. EPUB 2 NCX fallback
        if (titles.isEmpty() && opf.ncxPath() != null) {
            ZipArchiveEntry ncxEntry = findZipEntry(zipFile, opf.ncxPath());
            if (ncxEntry != null) {
                String ncxDir = opf.ncxPath().contains("/")
                        ? opf.ncxPath().substring(0, opf.ncxPath().lastIndexOf('/') + 1)
                        : opfDir;
                try (InputStream is = zipFile.getInputStream(ncxEntry)) {
                    DocumentBuilder builder = SecureXmlUtils.createSecureDocumentBuilder(true);
                    org.w3c.dom.Document xml = builder.parse(is);
                    NodeList navPoints = xml.getElementsByTagNameNS("*", "navPoint");
                    if (navPoints.getLength() == 0) {
                        navPoints = xml.getElementsByTagName("navPoint");
                    }
                    for (int i = 0; i < navPoints.getLength(); i++) {
                        org.w3c.dom.Element np = (org.w3c.dom.Element) navPoints.item(i);
                        NodeList texts = np.getElementsByTagNameNS("*", "text");
                        if (texts.getLength() == 0) {
                            texts = np.getElementsByTagName("text");
                        }
                        NodeList contents = np.getElementsByTagNameNS("*", "content");
                        if (contents.getLength() == 0) {
                            contents = np.getElementsByTagName("content");
                        }
                        if (texts.getLength() > 0 && contents.getLength() > 0) {
                            String label = ArabicSearchNormalizer.normalizeDisplay(texts.item(0).getTextContent());
                            String src = decodeHref(((org.w3c.dom.Element) contents.item(0)).getAttribute("src"));
                            if (!label.isBlank() && !src.isBlank()) {
                                String resolved = normalizeZipPath(ncxDir + stripFragment(src));
                                titles.putIfAbsent(resolved, truncateTitle(label));
                                titles.putIfAbsent(stripFragment(src), truncateTitle(label));
                            }
                        }
                    }
                } catch (Exception e) {
                    log.debug("Could not parse EPUB2 NCX TOC: {}", e.getMessage());
                }
            }
        }
        return titles;
    }

    private static ZipArchiveEntry findZipEntry(ZipFile zipFile, String path) {
        if (path == null) {
            return null;
        }
        ZipArchiveEntry exact = zipFile.getEntry(path);
        if (exact != null) {
            return exact;
        }
        var entries = zipFile.getEntries();
        while (entries.hasMoreElements()) {
            ZipArchiveEntry candidate = entries.nextElement();
            if (candidate.getName().equalsIgnoreCase(path)) {
                return candidate;
            }
        }
        return null;
    }

    private static boolean isHtmlLike(String mediaType, String href) {
        if (mediaType != null) {
            String mt = mediaType.toLowerCase();
            if (mt.contains("xhtml") || mt.contains("html")) {
                return true;
            }
        }
        String lower = href.toLowerCase();
        return lower.endsWith(".xhtml") || lower.endsWith(".html") || lower.endsWith(".htm") || lower.endsWith(".xml");
    }

    private static String stripFragment(String href) {
        int hash = href.indexOf('#');
        return hash >= 0 ? href.substring(0, hash) : href;
    }

    private static String decodeHref(String href) {
        if (href == null) {
            return "";
        }
        try {
            return java.net.URLDecoder.decode(href, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return href;
        }
    }

    private static String normalizeZipPath(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String slash = raw.replace('\\', '/');
        String[] parts = slash.split("/");
        List<String> stack = new ArrayList<>(parts.length);
        for (String part : parts) {
            if (part.isEmpty() || ".".equals(part)) {
                continue;
            }
            if ("..".equals(part)) {
                if (!stack.isEmpty()) {
                    stack.removeLast();
                }
            } else {
                stack.add(part);
            }
        }
        return String.join("/", stack);
    }

    private static String truncateTitle(String s) {
        return s.length() > 300 ? s.substring(0, 300) : s;
    }

    record ExtractedXhtml(String text, String headingTitle) {
    }

    private record ManifestEntry(String relativeHref, String resolvedPath, String mediaType) {
    }

    private record SpineTarget(String relativeHref, String resolvedZipPath) {
    }

    private record OpfStructure(List<SpineTarget> spineHrefs, String navPath, String ncxPath) {
    }
}
