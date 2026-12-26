package org.booklore.service.metadata.writer;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.model.ZipParameters;
import net.lingala.zip4j.model.enums.CompressionMethod;
import org.apache.commons.lang3.StringUtils;
import org.booklore.model.MetadataClearFlags;
import org.booklore.model.dto.settings.MetadataPersistenceSettings;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.service.appsettings.AppSettingService;
import org.booklore.util.FileService;
import org.booklore.util.EpubCover;
import org.booklore.util.SafeFiles;
import org.booklore.util.SecureXmlUtils;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathFactory;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Objects;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

@Slf4j
@Component
@RequiredArgsConstructor
public class EpubMetadataWriter implements MetadataWriter {

    private static final String OPF_NS = "http://www.idpf.org/2007/opf";
    private static final CoverWriteResult SAVING_OFF =
            CoverWriteResult.skipped("Saving to EPUB files is turned off, or the file is over the size limit");
    private final AppSettingService appSettingService;
    private final FileService fileService;

    @Override
    public void saveMetadataToFile(File epubFile, BookMetadataEntity metadata, String thumbnailUrl, MetadataClearFlags clear) {
        if (!shouldSaveMetadataToFile(epubFile)) {
            return;
        }

        Path tempDir = null;
        try {
            tempDir = Files.createTempDirectory("epub_edit_" + UUID.randomUUID());
            try (ZipFile zipFile = new ZipFile(epubFile)) {
                zipFile.extractAll(tempDir.toString());
            }

            File opfFile = findOpfFile(tempDir.toFile());
            if (opfFile == null) {
                log.warn("Could not locate OPF file in EPUB");
                return;
            }

            DocumentBuilder builder = SecureXmlUtils.createSecureDocumentBuilder(true);
            Document opfDoc = builder.parse(opfFile);

            NodeList metadataList = opfDoc.getElementsByTagNameNS(OPF_NS, "metadata");
            Element metadataElement = (Element) metadataList.item(0);
            final String DC_NS = "http://purl.org/dc/elements/1.1/";

            boolean[] hasChanges = {false};
            MetadataCopyHelper helper = new MetadataCopyHelper(metadata);

            helper.copyTitle(clear != null && clear.isTitle(), val -> {
                replaceAndTrackChange(opfDoc, metadataElement, "title", DC_NS, val, hasChanges);
                if (StringUtils.isNotBlank(metadata.getSubtitle())) {
                    addSubtitleToTitle(metadataElement, opfDoc, metadata.getSubtitle());
                }
                markMainTitle(metadataElement, opfDoc);
            });
            helper.copyDescription(clear != null && clear.isDescription(), val -> replaceAndTrackChange(opfDoc, metadataElement, "description", DC_NS, val, hasChanges));
            helper.copyPublisher(clear != null && clear.isPublisher(), val -> replaceAndTrackChange(opfDoc, metadataElement, "publisher", DC_NS, val, hasChanges));
            helper.copyPublishedDate(clear != null && clear.isPublishedDate(), val -> replaceAndTrackChange(opfDoc, metadataElement, "date", DC_NS, val != null ? val.toString() : null, hasChanges));
            helper.copyLanguage(clear != null && clear.isLanguage(), val -> replaceAndTrackChange(opfDoc, metadataElement, "language", DC_NS, val, hasChanges));

            helper.copyAuthors(clear != null && clear.isAuthors(), names -> {
                removeCreatorsByRole(metadataElement, "");
                removeCreatorsByRole(metadataElement, "aut");
                if (names != null) {
                    for (String name : names) {
                        String[] parts = name.split(" ", 2);
                        String first = parts.length > 1 ? parts[0] : "";
                        String last = parts.length > 1 ? parts[1] : parts[0];
                        String fileAs = last + ", " + first;
                        metadataElement.appendChild(createCreatorElement(opfDoc, metadataElement, name, fileAs, "aut"));
                    }
                }
                hasChanges[0] = true;
            });

            helper.copyCategories(clear != null && clear.isCategories(), categories -> {
                removeElementsByTagNameNS(metadataElement, DC_NS, "subject");
                if (categories != null) {
                    for (String cat : categories.stream().map(String::trim).distinct().toList()) {
                        metadataElement.appendChild(createSubjectElement(opfDoc, cat));
                    }
                }
                hasChanges[0] = true;
            });

            helper.copySeriesName(clear != null && clear.isSeriesName(), val -> {
                replaceBelongsToCollection(metadataElement, opfDoc, metadata.getSeriesName(), metadata.getSeriesNumber(), hasChanges);
            });

            helper.copySeriesNumber(clear != null && clear.isSeriesNumber(), val -> {
                replaceBelongsToCollection(metadataElement, opfDoc, metadata.getSeriesName(), metadata.getSeriesNumber(), hasChanges);
            });

            helper.copyIsbn13(clear != null && clear.isIsbn13(), val -> {
                removeIdentifierByUrn(metadataElement, "isbn");
                if (val != null && !val.isBlank()) {
                    metadataElement.appendChild(createIdentifierElement(opfDoc, "isbn", val));
                }
                hasChanges[0] = true;
            });
            helper.copyIsbn10(clear != null && clear.isIsbn10(), val -> {
                if (val != null && !val.isBlank()) {
                    metadataElement.appendChild(createIdentifierElement(opfDoc, "isbn", val));
                }
                hasChanges[0] = true;
            });
            helper.copyAsin(clear != null && clear.isAsin(), val -> {
                removeIdentifierByUrn(metadataElement, "amazon");
                if (val != null && !val.isBlank()) {
                    metadataElement.appendChild(createIdentifierElement(opfDoc, "amazon", val));
                }
                hasChanges[0] = true;
            });
            helper.copyGoodreadsId(clear != null && clear.isGoodreadsId(), val -> {
                removeIdentifierByUrn(metadataElement, "goodreads");
                if (val != null && !val.isBlank()) {
                    metadataElement.appendChild(createIdentifierElement(opfDoc, "goodreads", val));
                }
                hasChanges[0] = true;
            });
            helper.copyGoogleId(clear != null && clear.isGoogleId(), val -> {
                removeIdentifierByUrn(metadataElement, "google");
                if (val != null && !val.isBlank()) {
                    metadataElement.appendChild(createIdentifierElement(opfDoc, "google", val));
                }
                hasChanges[0] = true;
            });
            helper.copyComicvineId(clear != null && clear.isComicvineId(), val -> {
                removeIdentifierByUrn(metadataElement, "comicvine");
                if (val != null && !val.isBlank()) {
                    metadataElement.appendChild(createIdentifierElement(opfDoc, "comicvine", val));
                }
                hasChanges[0] = true;
            });
            helper.copyHardcoverId(clear != null && clear.isHardcoverId(), val -> {
                removeIdentifierByUrn(metadataElement, "hardcover");
                if (val != null && !val.isBlank()) {
                    metadataElement.appendChild(createIdentifierElement(opfDoc, "hardcover", val));
                }
                hasChanges[0] = true;
            });
            helper.copyHardcoverBookId(clear != null && clear.isHardcoverBookId(), val -> {
                removeIdentifierByUrn(metadataElement, "hardcoverbook");
                if (val != null && !val.isBlank()) {
                    metadataElement.appendChild(createIdentifierElement(opfDoc, "hardcoverbook", val));
                }
                hasChanges[0] = true;
            });
            helper.copyLubimyczytacId(clear != null && clear.isLubimyczytacId(), val -> {
                removeIdentifierByUrn(metadataElement, "lubimyczytac");
                if (val != null && !val.isBlank()) {
                    metadataElement.appendChild(createIdentifierElement(opfDoc, "lubimyczytac", val));
                }
                hasChanges[0] = true;
            });
            helper.copyRanobedbId(clear != null && clear.isRanobedbId(), val -> {
                removeIdentifierByUrn(metadataElement, "ranobedb");
                if (val != null && !val.isBlank()) {
                    metadataElement.appendChild(createIdentifierElement(opfDoc, "ranobedb", val));
                }
                hasChanges[0] = true;
            });
            helper.copyApplebooksId(clear != null && clear.isApplebooksId(), val -> {
                removeIdentifierByUrn(metadataElement, "applebooks");
                if (val != null && !val.isBlank()) {
                    metadataElement.appendChild(createIdentifierElement(opfDoc, "applebooks", val));
                }
                hasChanges[0] = true;
            });
            helper.copySmashwordsId(clear != null && clear.isSmashwordsId(), val -> {
                removeIdentifierByUrn(metadataElement, "smashwords");
                if (val != null && !val.isBlank()) {
                    metadataElement.appendChild(createIdentifierElement(opfDoc, "smashwords", val));
                }
                hasChanges[0] = true;
            });

            EpubCover.Written cover = null;
            if (StringUtils.isNotBlank(thumbnailUrl)) {
                byte[] coverData = loadImage(thumbnailUrl);
                if (coverData != null) {
                    // A cover that can't be written mustn't stop the rest of the metadata being saved.
                    try {
                        cover = EpubCover.apply(tempDir, opfFile.toPath(), opfDoc, coverData);
                        hasChanges[0] = true;
                    } catch (IOException e) {
                        log.warn("Couldn't write the cover into EPUB {}: {}", epubFile.getName(), e.getMessage());
                    }
                }
            }

            if (hasChanges[0]) {
                addBookloreMetadata(metadataElement, opfDoc, metadata);
                cleanupCalibreArtifacts(metadataElement, opfDoc);
                organizeMetadataElements(metadataElement);
                removeEmptyTextNodes(opfDoc);
                Transformer transformer = TransformerFactory.newInstance().newTransformer();
                transformer.setOutputProperty(OutputKeys.INDENT, "yes");
                transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
                transformer.transform(new DOMSource(opfDoc), new StreamResult(opfFile));

                replaceEpub(epubFile, tempDir);

                log.info("Metadata updated in EPUB: {}", epubFile.getName());
                if (cover != null) {
                    String problem = EpubCover.confirm(epubFile.toPath(), cover);
                    if (problem != null) {
                        log.warn("The cover written into EPUB {} didn't check out: {}", epubFile.getName(), problem);
                    }
                }
            } else {
                log.info("No changes detected. Skipping EPUB write for: {}", epubFile.getName());
            }
        } catch (Exception e) {
            // The original is only ever replaced by a complete, checked file, so nothing to restore.
            log.warn("Failed to write metadata to EPUB file {}: {}", epubFile.getName(), e.getMessage(), e);
        } finally {
            if (tempDir != null) {
                deleteDirectoryRecursively(tempDir);
            }
        }
    }

    private void updateIdentifier(Element metadataElement, Document opfDoc, String scheme, String idValue, boolean[] hasChanges) {
        removeIdentifierByScheme(metadataElement, scheme);
        if (idValue != null && !idValue.isBlank()) {
            metadataElement.appendChild(createIdentifierElement(opfDoc, scheme, idValue));
        }
        hasChanges[0] = true;
    }

    private void replaceAndTrackChange(Document doc, Element parent, String tag, String ns, String val, boolean[] flag) {
        if (replaceElementText(doc, parent, tag, ns, val, false)) flag[0] = true;
    }

    private void replaceMetaElement(Element metadataElement, Document doc, String name, String newVal, boolean[] flag) {
        String existing = getMetaContentByName(metadataElement, name);
        if (!Objects.equals(existing, newVal)) {
            removeMetaByName(metadataElement, name);
            if (newVal != null) metadataElement.appendChild(createMetaElement(doc, name, newVal));
            flag[0] = true;
        }
    }

    private boolean replaceElementText(Document doc, Element parent, String tagName, String namespaceURI, String newValue, boolean restoreMode) {
        NodeList nodes = parent.getElementsByTagNameNS(namespaceURI, tagName);
        String currentValue = null;
        if (nodes.getLength() > 0) {
            currentValue = nodes.item(0).getTextContent();
        }

        boolean changed = !Objects.equals(currentValue, newValue);

        for (int i = nodes.getLength() - 1; i >= 0; i--) {
            parent.removeChild(nodes.item(i));
        }

        if (newValue != null) {
            Element newElem = doc.createElementNS(namespaceURI, tagName);
            newElem.setPrefix("dc");
            newElem.setTextContent(newValue);
            parent.appendChild(newElem);
        } else if (restoreMode) {
            changed = true;
        }

        return changed;
    }


    @Override
    public CoverWriteResult replaceCoverImageFromBytes(File epubFile, byte[] file) {
        if (!shouldSaveMetadataToFile(epubFile)) {
            return SAVING_OFF;
        }
        if (file == null || file.length == 0) {
            log.warn("Cover update failed: empty or null byte array.");
            return CoverWriteResult.failed("The cover image was empty");
        }

        return replaceCoverImageInternal(epubFile, file, "byte array");
    }

    @Override
    public CoverWriteResult replaceCoverImageFromUpload(File epubFile, MultipartFile multipartFile) {
        if (!shouldSaveMetadataToFile(epubFile)) {
            return SAVING_OFF;
        }
        if (multipartFile == null || multipartFile.isEmpty()) {
            log.warn("Cover upload failed: empty or null file.");
            return CoverWriteResult.failed("The uploaded cover was empty");
        }

        try {
            byte[] coverData = multipartFile.getBytes();
            return replaceCoverImageInternal(epubFile, coverData, "upload");
        } catch (IOException e) {
            log.warn("Failed to read uploaded cover image: {}", e.getMessage(), e);
            return CoverWriteResult.failed("The uploaded cover couldn't be read");
        }
    }

    @Override
    public CoverWriteResult replaceCoverImageFromUrl(File epubFile, String url) {
        if (!shouldSaveMetadataToFile(epubFile)) {
            return SAVING_OFF;
        }
        if (url == null || url.isBlank()) {
            log.warn("Cover update via URL failed: empty or null URL.");
            return CoverWriteResult.failed("No cover URL was given");
        }

        byte[] coverData = loadImage(url);
        if (coverData == null) {
            log.warn("Failed to load image from URL: {}", url);
            return CoverWriteResult.failed("The cover couldn't be downloaded");
        }

        return replaceCoverImageInternal(epubFile, coverData, "URL");
    }

    /**
     * Writes the cover, then reads the saved file back to confirm it now carries exactly that image
     * as a cover readers can find and decode.
     */
    private CoverWriteResult replaceCoverImageInternal(File epubFile, byte[] coverData, String source) {
        Path tempDir = null;
        try {
            tempDir = Files.createTempDirectory("epub_cover_" + UUID.randomUUID());

            try (ZipFile zipFile = new ZipFile(epubFile)) {
                zipFile.extractAll(tempDir.toString());
            }

            File opfFile = findOpfFile(tempDir.toFile());
            if (opfFile == null) {
                log.warn("OPF file not found in EPUB: {}", epubFile.getName());
                return CoverWriteResult.failed("The EPUB has no package file to record the cover in");
            }

            DocumentBuilder builder = SecureXmlUtils.createSecureDocumentBuilder(true);
            Document opfDoc = builder.parse(opfFile);

            EpubCover.Written written = EpubCover.apply(tempDir, opfFile.toPath(), opfDoc, coverData);

            removeEmptyTextNodes(opfDoc);
            Transformer transformer = TransformerFactory.newInstance().newTransformer();
            transformer.setOutputProperty(OutputKeys.INDENT, "yes");
            transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
            transformer.transform(new DOMSource(opfDoc), new StreamResult(opfFile));

            replaceEpub(epubFile, tempDir);

            String problem = EpubCover.confirm(epubFile.toPath(), written);
            if (problem != null) {
                log.warn("Cover written into EPUB {} from {} didn't check out: {}", epubFile.getName(), source, problem);
                return CoverWriteResult.failed("The cover was written but the file doesn't show it: " + problem);
            }
            log.info("Cover image updated and confirmed in EPUB from {}: {} ({}x{})", source, epubFile.getName(),
                    written.width(), written.height());
            return CoverWriteResult.written("Cover saved to the EPUB and confirmed (" + written.width() + "x" + written.height() + ")");
        } catch (Exception e) {
            log.warn("Failed to update EPUB cover image from {}: {}", source, e.getMessage(), e);
            return CoverWriteResult.failed("Couldn't write the cover into the EPUB: " + e.getMessage());
        } finally {
            if (tempDir != null) {
                deleteDirectoryRecursively(tempDir);
            }
        }
    }

    @Override
    public BookFileType getSupportedBookType() {
        return BookFileType.EPUB;
    }

    private File findOpfFile(File rootDir) {
        File[] matches = rootDir.listFiles(path -> path.isFile() && path.getName().endsWith(".opf"));
        if (matches != null && matches.length > 0) return matches[0];
        for (File file : Objects.requireNonNull(rootDir.listFiles())) {
            if (file.isDirectory()) {
                File child = findOpfFile(file);
                if (child != null) return child;
            }
        }
        return null;
    }

    private byte[] loadImage(String pathOrUrl) {
        // URLs come from book metadata, so they go through the SSRF-filtered download; a plain
        // openStream() would follow redirects into the local network.
        if (pathOrUrl.startsWith("http://") || pathOrUrl.startsWith("https://")) {
            try {
                return fileService.downloadImageBytes(pathOrUrl);
            } catch (IOException e) {
                log.warn("Failed to load image from {}: {}", pathOrUrl, e.getMessage());
                return null;
            }
        }
        try (InputStream stream = new FileInputStream(pathOrUrl)) {
            return stream.readAllBytes();
        } catch (IOException e) {
            log.warn("Failed to load image from {}: {}", pathOrUrl, e.getMessage());
            return null;
        }
    }

    private void addFolderContentsToZip(ZipFile zipFile, File baseDir, File currentDir) throws IOException {
        // EPUB spec requires mimetype to be the first entry in the ZIP, uncompressed (STORED)
        if (baseDir.equals(currentDir)) {
            File mimetypeFile = new File(baseDir, "mimetype");
            if (mimetypeFile.exists()) {
                ZipParameters mimetypeParams = new ZipParameters();
                mimetypeParams.setFileNameInZip("mimetype");
                mimetypeParams.setCompressionMethod(CompressionMethod.STORE);
                zipFile.addFile(mimetypeFile, mimetypeParams);
            } else {
                log.warn("EPUB mimetype file not found in extracted directory — output may be spec-invalid");
            }
        }

        File[] files = Objects.requireNonNull(currentDir.listFiles());
        for (File file : files) {
            if (file.isDirectory()) {
                addFolderContentsToZip(zipFile, baseDir, file);
            } else {
                // Skip mimetype — already added as the first entry
                String relativePath = baseDir.toPath().relativize(file.toPath()).toString().replace(File.separatorChar, '/');
                if ("mimetype".equals(relativePath)) {
                    continue;
                }
                ZipParameters params = new ZipParameters();
                params.setFileNameInZip(relativePath);
                zipFile.addFile(file, params);
            }
        }
    }

    private void removeMetaByName(Element metadataElement, String name) {
        NodeList metas = metadataElement.getElementsByTagNameNS("*", "meta");
        for (int i = metas.getLength() - 1; i >= 0; i--) {
            Element meta = (Element) metas.item(i);
            if (name.equals(meta.getAttribute("name"))) {
                metadataElement.removeChild(meta);
            }
        }
    }

    private void removeMetaByRefines(Element metadataElement, String refines) {
        NodeList metas = metadataElement.getElementsByTagNameNS("*", "meta");
        for (int i = metas.getLength() - 1; i >= 0; i--) {
            Element meta = (Element) metas.item(i);
            if (refines.equals(meta.getAttribute("refines"))) {
                metadataElement.removeChild(meta);
            }
        }
    }

    private Element createMetaElement(Document doc, String name, String content) {
        Element meta = doc.createElementNS(doc.getDocumentElement().getNamespaceURI(), "meta");
        meta.setAttribute("name", name);
        meta.setAttribute("content", content);
        return meta;
    }

    private void removeIdentifierByScheme(Element metadataElement, String scheme) {
        NodeList identifiers = metadataElement.getElementsByTagNameNS("*", "identifier");
        for (int i = identifiers.getLength() - 1; i >= 0; i--) {
            Element idElement = (Element) identifiers.item(i);
            if (scheme.equalsIgnoreCase(idElement.getAttributeNS(OPF_NS, "scheme"))) {
                metadataElement.removeChild(idElement);
            }
        }
    }
    private void removeIdentifierByUrn(Element metadataElement, String urnScheme) {
        NodeList identifiers = metadataElement.getElementsByTagNameNS("*", "identifier");
        String urnPrefix = "urn:" + urnScheme.toLowerCase() + ":";
        String oldPrefix = urnScheme.toLowerCase() + ":";
        for (int i = identifiers.getLength() - 1; i >= 0; i--) {
            Element idElement = (Element) identifiers.item(i);
            String content = idElement.getTextContent().trim().toLowerCase();
            if (content.startsWith(urnPrefix) || content.startsWith(oldPrefix)) {
                metadataElement.removeChild(idElement);
            }
        }
    }

    private Element createIdentifierElement(Document doc, String scheme, String value) {
        Element id = doc.createElementNS("http://purl.org/dc/elements/1.1/", "identifier");
        id.setPrefix("dc");
        id.setTextContent("urn:" + scheme.toLowerCase() + ":" + value);
        return id;
    }

    private void removeElementsByTagNameNS(Element parent, String namespaceURI, String localName) {
        NodeList nodes = parent.getElementsByTagNameNS(namespaceURI, localName);
        for (int i = nodes.getLength() - 1; i >= 0; i--) {
            parent.removeChild(nodes.item(i));
        }
    }

    private void removeCreatorsByRole(Element metadataElement, String role) {
        NodeList creators = metadataElement.getElementsByTagNameNS("*", "creator");
        for (int i = creators.getLength() - 1; i >= 0; i--) {
            Element creatorElement = (Element) creators.item(i);
            String id = creatorElement.getAttribute("id");
            String creatorRole = creatorElement.getAttributeNS(OPF_NS, "role");
            if (StringUtils.isNotBlank(id) && StringUtils.isBlank(creatorRole)) {
                // Finds any matching role meta tags for this creator ID
                Element meta = getMetaElementByFilter(metadataElement, el -> ("role".equals(el.getAttribute("property")) && "#".concat(id).equals(el.getAttribute("refines"))));
                if (meta != null) {
                    creatorRole = meta.hasAttribute("content") ? meta.getAttribute("content").trim() : meta.getTextContent().trim();
                }
            }
            if (role.equalsIgnoreCase(creatorRole)) {
                metadataElement.removeChild(creatorElement);
                if (StringUtils.isNotBlank(id)) {
                    removeMetaByRefines(metadataElement, "#".concat(id));
                }
            }
        }
    }

    private Element createCreatorElement(Document doc, Element metadataElement, String fullName, String fileAs, String role) {
        Element creator = doc.createElementNS("http://purl.org/dc/elements/1.1/", "creator");
        creator.setPrefix("dc");
        creator.setTextContent(fullName);

        boolean isEpub3 = isEpub3(doc);

        if (isEpub3) {
            // EPUB3: use <meta refines="#id"> elements instead of opf: attributes
            String creatorId = "creator-" + UUID.randomUUID().toString().substring(0, 8);
            creator.setAttribute("id", creatorId);

            if (fileAs != null) {
                Element fileAsMeta = doc.createElementNS(OPF_NS, "meta");
                fileAsMeta.setPrefix("opf");
                fileAsMeta.setAttribute("refines", "#" + creatorId);
                fileAsMeta.setAttribute("property", "file-as");
                fileAsMeta.setTextContent(fileAs);
                metadataElement.appendChild(fileAsMeta);
            }
            if (role != null) {
                Element roleMeta = doc.createElementNS(OPF_NS, "meta");
                roleMeta.setPrefix("opf");
                roleMeta.setAttribute("refines", "#" + creatorId);
                roleMeta.setAttribute("property", "role");
                roleMeta.setAttribute("scheme", "marc:relators");
                roleMeta.setTextContent(role);
                metadataElement.appendChild(roleMeta);
            }
        } else {
            // EPUB2: use opf: attributes directly on dc:creator
            if (fileAs != null) {
                creator.setAttributeNS(OPF_NS, "opf:file-as", fileAs);
            }
            if (role != null) {
                creator.setAttributeNS(OPF_NS, "opf:role", role);
            }
        }
        return creator;
    }

    private Element createSubjectElement(Document doc, String subject) {
        Element subj = doc.createElementNS("http://purl.org/dc/elements/1.1/", "subject");
        subj.setPrefix("dc");
        subj.setTextContent(subject);
        return subj;
    }

    private Element getMetaElementByFilter(Element metadataElement, java.util.function.Predicate<Element> filter) {
        NodeList metas = metadataElement.getElementsByTagNameNS("*", "meta");
        for (int i = 0; i < metas.getLength(); i++) {
            Element meta = (Element) metas.item(i);
            if (filter.test(meta)) {
                return meta;
            }
        }
        return null;
    }

    private String getMetaContentByName(Element metadataElement, String name) {
        Element meta = getMetaElementByFilter(metadataElement, el -> name.equals(el.getAttribute("name")));
        if (meta != null) {
            return meta.getAttribute("content");
        }
        return null;
    }

    // Zips the edited contents locally, checks the result and swaps it in with SafeFiles: readers
    // stream directly from disk (FileStreamingService), so the path must never be missing or point
    // at a partial file, and a damaged rebuild must never replace the original.
    private void replaceEpub(File epubFile, Path extractedDir) throws IOException {
        SafeFiles.replace(epubFile.toPath(), local -> {
            try (ZipFile zip = new ZipFile(local.toFile())) {
                addFolderContentsToZip(zip, extractedDir.toFile(), extractedDir.toFile());
            }
            return true;
        });
    }

    private void deleteDirectoryRecursively(Path dir) {
        try (var pathStream = Files.walk(dir)) {
            pathStream
                    .sorted(Comparator.reverseOrder())
                    .forEach(path -> {
                        try {
                            Files.delete(path);
                        } catch (IOException e) {
                            log.warn("Failed to delete temp file/directory: {}", path, e);
                        }
                    });
        } catch (IOException e) {
            log.warn("Failed to clean up temporary directory: {}", dir, e);
        }
    }

    public boolean shouldSaveMetadataToFile(File epubFile) {
        MetadataPersistenceSettings.SaveToOriginalFile settings = appSettingService.getAppSettings().getMetadataPersistenceSettings().getSaveToOriginalFile();

        MetadataPersistenceSettings.FormatSettings epubSettings = settings.getEpub();
        if (epubSettings == null || !epubSettings.isEnabled()) {
            log.debug("EPUB metadata writing is disabled. Skipping: {}", epubFile.getName());
            return false;
        }

        long fileSizeInMb = epubFile.length() / (1024 * 1024);
        if (fileSizeInMb > epubSettings.getMaxFileSizeInMb()) {
            log.info("EPUB file {} ({} MB) exceeds max size limit ({} MB). Skipping metadata write.", epubFile.getName(), fileSizeInMb, epubSettings.getMaxFileSizeInMb());
            return false;
        }

        return true;
    }

    private void removeEmptyTextNodes(Document doc) {
        try {
            XPath xpath = XPathFactory.newInstance().newXPath();
            NodeList emptyTextNodes = (NodeList) xpath.evaluate("//text()[normalize-space(.)='']", doc, XPathConstants.NODESET);

            for (int i = 0; i < emptyTextNodes.getLength(); i++) {
                Node emptyTextNode = emptyTextNodes.item(i);
                emptyTextNode.getParentNode().removeChild(emptyTextNode);
            }
        } catch (Exception e) {
            log.warn("Failed to remove empty text nodes", e);
        }
    }

    private boolean isEpub3(Document doc) {
        String version = doc.getDocumentElement().getAttribute("version");
        return version != null && version.trim().startsWith("3");
    }

    private void removeAllBookloreMetadata(Element metadataElement) {
        NodeList metas = metadataElement.getElementsByTagNameNS("*", "meta");
        for (int i = metas.getLength() - 1; i >= 0; i--) {
            Element meta = (Element) metas.item(i);
            String property = meta.getAttribute("property");
            String name = meta.getAttribute("name");
            if (property.startsWith("booklore:") || name.startsWith("booklore:")) {
                metadataElement.removeChild(meta);
            }
        }
    }

    private void replaceBelongsToCollection(Element metadataElement, Document doc, String seriesName, Float seriesNumber, boolean[] hasChanges) {
        boolean epub3 = isEpub3(doc);

        // Remove existing EPUB3 collection metas
        NodeList metas = metadataElement.getElementsByTagNameNS("*", "meta");
        for (int i = metas.getLength() - 1; i >= 0; i--) {
            Element meta = (Element) metas.item(i);
            String property = meta.getAttribute("property");
            String name = meta.getAttribute("name");
            if ("belongs-to-collection".equals(property) || "collection-type".equals(property) || "group-position".equals(property)) {
                String id = meta.getAttribute("id");
                metadataElement.removeChild(meta);
                if (StringUtils.isNotBlank(id)) {
                    removeMetaByRefines(metadataElement, "#" + id);
                }
            }
            // Also remove EPUB2-style series metas
            if ("calibre:series".equals(name) || "calibre:series_index".equals(name)) {
                metadataElement.removeChild(meta);
            }
        }
        
        if (StringUtils.isNotBlank(seriesName)) {
            if (epub3) {
                // EPUB3: use belongs-to-collection with refines
                String collectionId = "collection-" + UUID.randomUUID().toString().substring(0, 8);

                Element collectionMeta = doc.createElementNS(OPF_NS, "meta");
                collectionMeta.setPrefix("opf");
                collectionMeta.setAttribute("id", collectionId);
                collectionMeta.setAttribute("property", "belongs-to-collection");
                collectionMeta.setTextContent(seriesName);
                metadataElement.appendChild(collectionMeta);

                Element typeMeta = doc.createElementNS(OPF_NS, "meta");
                typeMeta.setPrefix("opf");
                typeMeta.setAttribute("property", "collection-type");
                typeMeta.setAttribute("refines", "#" + collectionId);
                typeMeta.setTextContent("series");
                metadataElement.appendChild(typeMeta);

                if (seriesNumber != null && seriesNumber > 0) {
                    Element positionMeta = doc.createElementNS(OPF_NS, "meta");
                    positionMeta.setPrefix("opf");
                    positionMeta.setAttribute("property", "group-position");
                    positionMeta.setAttribute("refines", "#" + collectionId);
                    if (seriesNumber % 1.0f == 0) {
                        positionMeta.setTextContent(String.format("%.0f", seriesNumber));
                    } else {
                        positionMeta.setTextContent(String.valueOf(seriesNumber));
                    }
                    metadataElement.appendChild(positionMeta);
                }
            } else {
                // EPUB2: use calibre:series convention (widely supported by e-readers)
                Element seriesMeta = doc.createElementNS(doc.getDocumentElement().getNamespaceURI(), "meta");
                seriesMeta.setAttribute("name", "calibre:series");
                seriesMeta.setAttribute("content", seriesName);
                metadataElement.appendChild(seriesMeta);

                if (seriesNumber != null && seriesNumber > 0) {
                    Element indexMeta = doc.createElementNS(doc.getDocumentElement().getNamespaceURI(), "meta");
                    indexMeta.setAttribute("name", "calibre:series_index");
                    if (seriesNumber % 1.0f == 0) {
                        indexMeta.setAttribute("content", String.format("%.0f", seriesNumber));
                    } else {
                        indexMeta.setAttribute("content", String.valueOf(seriesNumber));
                    }
                    metadataElement.appendChild(indexMeta);
                }
            }
            
            hasChanges[0] = true;
        }
    }

    private void addSubtitleToTitle(Element metadataElement, Document doc, String subtitle) {
        final String DC_NS = "http://purl.org/dc/elements/1.1/";
        boolean epub3 = isEpub3(doc);

        // Remove existing subtitle elements (both EPUB2 and EPUB3 forms)
        NodeList metas = metadataElement.getElementsByTagNameNS("*", "meta");
        for (int i = metas.getLength() - 1; i >= 0; i--) {
            Element meta = (Element) metas.item(i);
            String property = meta.getAttribute("property");
            String refines = meta.getAttribute("refines");
            if ("title-type".equals(property) && "subtitle".equals(meta.getTextContent())) {
                if (StringUtils.isNotBlank(refines)) {
                    NodeList titles = metadataElement.getElementsByTagNameNS(DC_NS, "title");
                    for (int j = titles.getLength() - 1; j >= 0; j--) {
                        Element title = (Element) titles.item(j);
                        if (("#" + title.getAttribute("id")).equals(refines)) {
                            metadataElement.removeChild(title);
                            break;
                        }
                    }
                }
                metadataElement.removeChild(meta);
            }
        }

        if (epub3) {
            // EPUB3: add subtitle as separate dc:title with title-type refinement
            String subtitleId = "subtitle-" + UUID.randomUUID().toString().substring(0, 8);
            Element subtitleElement = doc.createElementNS(DC_NS, "title");
            subtitleElement.setPrefix("dc");
            subtitleElement.setAttribute("id", subtitleId);
            subtitleElement.setTextContent(subtitle);
            metadataElement.appendChild(subtitleElement);

            Element typeMeta = doc.createElementNS(OPF_NS, "meta");
            typeMeta.setPrefix("opf");
            typeMeta.setAttribute("refines", "#" + subtitleId);
            typeMeta.setAttribute("property", "title-type");
            typeMeta.setTextContent("subtitle");
            metadataElement.appendChild(typeMeta);
        }
        // EPUB2: subtitle is stored only via booklore:subtitle metadata (written in addBookloreMetadata).
        // No modification to dc:title is needed — this preserves round-trip fidelity.
    }

    /**
     * EPUB3: marks the title Trove wrote as the main one ({@code title-type main}). With a subtitle
     * there are two dc:title elements, and Kindle (Send to Kindle) can show the wrong one unless
     * the main title says so. Also drops refinements left pointing at the titles the rewrite
     * removed, such as an old {@code title-type main} for a title that's gone.
     */
    private void markMainTitle(Element metadataElement, Document doc) {
        if (!isEpub3(doc)) {
            return;
        }
        final String DC_NS = "http://purl.org/dc/elements/1.1/";
        Set<String> ids = new HashSet<>();
        NodeList all = doc.getElementsByTagNameNS("*", "*");
        for (int i = 0; i < all.getLength(); i++) {
            String id = ((Element) all.item(i)).getAttribute("id");
            if (!id.isEmpty()) {
                ids.add(id);
            }
        }

        NodeList metas = metadataElement.getElementsByTagNameNS("*", "meta");
        for (int i = metas.getLength() - 1; i >= 0; i--) {
            Element meta = (Element) metas.item(i);
            String refines = meta.getAttribute("refines");
            if (refines.startsWith("#") && !ids.contains(refines.substring(1))) {
                meta.getParentNode().removeChild(meta);
            }
        }

        // The rewritten main title is the one dc:title without an id (a subtitle always has one).
        NodeList titles = metadataElement.getElementsByTagNameNS(DC_NS, "title");
        Element main = null;
        for (int i = 0; i < titles.getLength(); i++) {
            Element title = (Element) titles.item(i);
            if (title.getAttribute("id").isEmpty()) {
                main = title;
                break;
            }
        }
        if (main == null) {
            return;
        }
        String mainId = ids.contains("main-title") ? "main-title-" + UUID.randomUUID().toString().substring(0, 8) : "main-title";
        main.setAttribute("id", mainId);
        Element typeMeta = doc.createElementNS(OPF_NS, "meta");
        typeMeta.setPrefix("opf");
        typeMeta.setAttribute("refines", "#" + mainId);
        typeMeta.setAttribute("property", "title-type");
        typeMeta.setTextContent("main");
        metadataElement.appendChild(typeMeta);
    }

    private void addBookloreMetadata(Element metadataElement, Document doc, BookMetadataEntity metadata) {
        boolean epub3 = isEpub3(doc);

        if (epub3) {
            Element packageElement = doc.getDocumentElement();
            String existingPrefix = packageElement.getAttribute("prefix");
            String bookloreNamespace = "booklore: http://booklore.org/metadata/1.0/";

            if (!existingPrefix.contains("booklore:")) {
                if (existingPrefix.isEmpty()) {
                    packageElement.setAttribute("prefix", bookloreNamespace);
                } else {
                    packageElement.setAttribute("prefix", existingPrefix.trim() + " " + bookloreNamespace);
                }
            }
        }
        
        removeAllBookloreMetadata(metadataElement);
        
        if (StringUtils.isNotBlank(metadata.getSubtitle())) {
            metadataElement.appendChild(createBookloreMetaElement(doc, "subtitle", metadata.getSubtitle(), epub3));
        }
        
        if (metadata.getPageCount() != null && metadata.getPageCount() > 0) {
            metadataElement.appendChild(createBookloreMetaElement(doc, "page_count", String.valueOf(metadata.getPageCount()), epub3));
        }
        
        if (metadata.getSeriesTotal() != null && metadata.getSeriesTotal() > 0) {
            metadataElement.appendChild(createBookloreMetaElement(doc, "series_total", String.valueOf(metadata.getSeriesTotal()), epub3));
        }
        
        if (metadata.getAmazonRating() != null && metadata.getAmazonRating() > 0) {
            metadataElement.appendChild(createBookloreMetaElement(doc, "amazon_rating", String.valueOf(metadata.getAmazonRating()), epub3));
        }
        
        if (metadata.getAmazonReviewCount() != null && metadata.getAmazonReviewCount() > 0) {
            metadataElement.appendChild(createBookloreMetaElement(doc, "amazon_review_count", String.valueOf(metadata.getAmazonReviewCount()), epub3));
        }
        
        if (metadata.getGoodreadsRating() != null && metadata.getGoodreadsRating() > 0) {
            metadataElement.appendChild(createBookloreMetaElement(doc, "goodreads_rating", String.valueOf(metadata.getGoodreadsRating()), epub3));
        }
        
        if (metadata.getGoodreadsReviewCount() != null && metadata.getGoodreadsReviewCount() > 0) {
            metadataElement.appendChild(createBookloreMetaElement(doc, "goodreads_review_count", String.valueOf(metadata.getGoodreadsReviewCount()), epub3));
        }
        
        if (metadata.getHardcoverRating() != null && metadata.getHardcoverRating() > 0) {
            metadataElement.appendChild(createBookloreMetaElement(doc, "hardcover_rating", String.valueOf(metadata.getHardcoverRating()), epub3));
        }
        
        if (metadata.getHardcoverReviewCount() != null && metadata.getHardcoverReviewCount() > 0) {
            metadataElement.appendChild(createBookloreMetaElement(doc, "hardcover_review_count", String.valueOf(metadata.getHardcoverReviewCount()), epub3));
        }
        
        if (metadata.getLubimyczytacRating() != null && metadata.getLubimyczytacRating() > 0) {
            metadataElement.appendChild(createBookloreMetaElement(doc, "lubimyczytac_rating", String.valueOf(metadata.getLubimyczytacRating()), epub3));
        }
        
        if (metadata.getRanobedbRating() != null && metadata.getRanobedbRating() > 0) {
            metadataElement.appendChild(createBookloreMetaElement(doc, "ranobedb_rating", String.valueOf(metadata.getRanobedbRating()), epub3));
        }

        if (metadata.getApplebooksRating() != null && metadata.getApplebooksRating() > 0) {
            metadataElement.appendChild(createBookloreMetaElement(doc, "applebooks_rating", String.valueOf(metadata.getApplebooksRating()), epub3));
        }

        if (metadata.getSmashwordsRating() != null && metadata.getSmashwordsRating() > 0) {
            metadataElement.appendChild(createBookloreMetaElement(doc, "smashwords_rating", String.valueOf(metadata.getSmashwordsRating()), epub3));
        }
        
        if (metadata.getMoods() != null && !metadata.getMoods().isEmpty()) {
            String moodsJson = "[" + String.join(", ", metadata.getMoods().stream()
                .map(mood -> "\"" + mood.getName().replace("\"", "\\\"") + "\"")
                .toList()) + "]";
            metadataElement.appendChild(createBookloreMetaElement(doc, "moods", moodsJson, epub3));
        }
        
        if (metadata.getTags() != null && !metadata.getTags().isEmpty()) {
            String tagsJson = "[" + String.join(", ", metadata.getTags().stream()
                .map(tag -> "\"" + tag.getName().replace("\"", "\\\"") + "\"")
                .toList()) + "]";
            metadataElement.appendChild(createBookloreMetaElement(doc, "tags", tagsJson, epub3));
        }

        if (metadata.getAgeRating() != null) {
            metadataElement.appendChild(createBookloreMetaElement(doc, "age_rating", String.valueOf(metadata.getAgeRating()), epub3));
        }

        if (StringUtils.isNotBlank(metadata.getContentRating())) {
            metadataElement.appendChild(createBookloreMetaElement(doc, "content_rating", metadata.getContentRating(), epub3));
        }
    }

    private Element createBookloreMetaElement(Document doc, String property, String value, boolean epub3) {
        if (epub3) {
            Element meta = doc.createElementNS(OPF_NS, "meta");
            meta.setPrefix("opf");
            meta.setAttribute("property", "booklore:" + property);
            meta.setTextContent(value);
            return meta;
        } else {
            // EPUB2: use name/content attribute form
            Element meta = doc.createElementNS(doc.getDocumentElement().getNamespaceURI(), "meta");
            meta.setAttribute("name", "booklore:" + property);
            meta.setAttribute("content", value);
            return meta;
        }
    }

    private void cleanupCalibreArtifacts(Element metadataElement, Document doc) {
        Element packageElement = doc.getDocumentElement();
        if (packageElement.hasAttribute("prefix")) {
            String prefix = packageElement.getAttribute("prefix");
            if (prefix.contains("calibre:")) {
                prefix = prefix.replaceAll("calibre:\\s*https?://[^\\s]+", "").trim();
                if (prefix.isEmpty()) {
                    packageElement.removeAttribute("prefix");
                } else {
                    packageElement.setAttribute("prefix", prefix);
                }
            }
        }
        
        if (metadataElement.hasAttribute("xmlns:calibre")) {
            metadataElement.removeAttribute("xmlns:calibre");
        }
        
        final String DC_NS = "http://purl.org/dc/elements/1.1/";
        NodeList identifiers = metadataElement.getElementsByTagNameNS(DC_NS, "identifier");
        for (int i = identifiers.getLength() - 1; i >= 0; i--) {
            Element idElement = (Element) identifiers.item(i);
            String content = idElement.getTextContent().trim().toLowerCase();
            if (content.startsWith("calibre:") || content.startsWith("urn:calibre:")) {
                metadataElement.removeChild(idElement);
            }
        }
        
        NodeList contributors = metadataElement.getElementsByTagNameNS(DC_NS, "contributor");
        for (int i = contributors.getLength() - 1; i >= 0; i--) {
            Element contributor = (Element) contributors.item(i);
            String text = contributor.getTextContent().toLowerCase();
            if (text.contains("calibre")) {
                String id = contributor.getAttribute("id");
                metadataElement.removeChild(contributor);
                if (StringUtils.isNotBlank(id)) {
                    removeMetaByRefines(metadataElement, "#" + id);
                }
            }
        }
        
        NodeList metas = metadataElement.getElementsByTagNameNS("*", "meta");
        for (int i = metas.getLength() - 1; i >= 0; i--) {
            Element meta = (Element) metas.item(i);
            String property = meta.getAttribute("property");
            String name = meta.getAttribute("name");
            
            boolean isCalibreSeries = !isEpub3(doc) && ("calibre:series".equals(name) || "calibre:series_index".equals(name));
            if (!isCalibreSeries && (property.startsWith("calibre:") || name.startsWith("calibre:"))) {
                metadataElement.removeChild(meta);
            }
        }
    }

    private void organizeMetadataElements(Element metadataElement) {
        final String DC_NS = "http://purl.org/dc/elements/1.1/";
        java.util.List<Element> identifiers = new java.util.ArrayList<>();
        java.util.List<Element> titles = new java.util.ArrayList<>();
        java.util.List<Element> creators = new java.util.ArrayList<>();
        java.util.List<Element> contributors = new java.util.ArrayList<>();
        java.util.List<Element> languages = new java.util.ArrayList<>();
        java.util.List<Element> dates = new java.util.ArrayList<>();
        java.util.List<Element> publishers = new java.util.ArrayList<>();
        java.util.List<Element> descriptions = new java.util.ArrayList<>();
        java.util.List<Element> subjects = new java.util.ArrayList<>();
        java.util.List<Element> seriesMetas = new java.util.ArrayList<>();
        java.util.List<Element> bookloreMetas = new java.util.ArrayList<>();
        java.util.List<Element> modifiedMetas = new java.util.ArrayList<>();
        java.util.List<Element> otherMetas = new java.util.ArrayList<>();
        
        NodeList allChildren = metadataElement.getChildNodes();
        for (int i = 0; i < allChildren.getLength(); i++) {
            Node node = allChildren.item(i);
            if (node.getNodeType() != Node.ELEMENT_NODE) continue;
            Element elem = (Element) node;
            String localName = elem.getLocalName();
            String ns = elem.getNamespaceURI();
            
            if (DC_NS.equals(ns)) {
                switch (localName) {
                    case "identifier" -> identifiers.add(elem);
                    case "title" -> titles.add(elem);
                    case "creator" -> creators.add(elem);
                    case "contributor" -> contributors.add(elem);
                    case "language" -> languages.add(elem);
                    case "date" -> dates.add(elem);
                    case "publisher" -> publishers.add(elem);
                    case "description" -> descriptions.add(elem);
                    case "subject" -> subjects.add(elem);
                }
            } else if ("meta".equals(localName)) {
                String property = elem.getAttribute("property");
                String name = elem.getAttribute("name");
                if (property.startsWith("booklore:") || name.startsWith("booklore:")) {
                    bookloreMetas.add(elem);
                } else if (property.equals("dcterms:modified") || property.equals("calibre:timestamp")) {
                    modifiedMetas.add(elem);
                } else if (property.equals("belongs-to-collection") || property.equals("collection-type") || property.equals("group-position")
                        || "calibre:series".equals(name) || "calibre:series_index".equals(name)) {
                    seriesMetas.add(elem);
                } else {
                    otherMetas.add(elem);
                }
            }
        }
        
        while (metadataElement.hasChildNodes()) {
            metadataElement.removeChild(metadataElement.getFirstChild());
        }
        
        identifiers.forEach(metadataElement::appendChild);
        titles.forEach(metadataElement::appendChild);
        creators.forEach(metadataElement::appendChild);
        contributors.forEach(metadataElement::appendChild);
        languages.forEach(metadataElement::appendChild);
        dates.forEach(metadataElement::appendChild);
        publishers.forEach(metadataElement::appendChild);
        descriptions.forEach(metadataElement::appendChild);
        subjects.forEach(metadataElement::appendChild);
        seriesMetas.forEach(metadataElement::appendChild);
        modifiedMetas.forEach(metadataElement::appendChild);
        otherMetas.forEach(metadataElement::appendChild);
        bookloreMetas.forEach(metadataElement::appendChild);
    }
}
