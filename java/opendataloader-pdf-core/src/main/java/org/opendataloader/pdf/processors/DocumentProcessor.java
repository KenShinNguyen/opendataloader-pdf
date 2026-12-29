/*
 * Copyright 2025-2026 Hancom Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.opendataloader.pdf.processors;

import org.opendataloader.pdf.containers.StaticLayoutContainers;
import org.opendataloader.pdf.hybrid.ElementMetadata;
import org.opendataloader.pdf.processors.readingorder.XYCutPlusPlusSorter;
import org.opendataloader.pdf.json.JsonWriter;
import org.opendataloader.pdf.markdown.MarkdownGenerator;
import org.opendataloader.pdf.markdown.MarkdownGeneratorFactory;
import org.opendataloader.pdf.markdown.MarkdownSyntax;
import org.opendataloader.pdf.html.HtmlGenerator;
import org.opendataloader.pdf.html.HtmlGeneratorFactory;
import org.opendataloader.pdf.pdf.PDFWriter;
import org.opendataloader.pdf.api.Config;
import org.opendataloader.pdf.text.TextGenerator;
import org.opendataloader.pdf.utils.ContentSanitizer;
import org.opendataloader.pdf.utils.FileUtils;
import org.opendataloader.pdf.utils.ImagesUtils;
import org.opendataloader.pdf.utils.PdfRepairer;
import org.opendataloader.pdf.utils.TextNodeUtils;
import org.verapdf.as.ASAtom;
import org.verapdf.containers.StaticCoreContainers;
import org.verapdf.cos.COSDictionary;
import org.verapdf.cos.COSObjType;
import org.verapdf.cos.COSObject;
import org.verapdf.cos.COSTrailer;
import org.verapdf.exceptions.InvalidPasswordException;
import org.verapdf.gf.model.impl.containers.StaticStorages;
import org.verapdf.gf.model.impl.cos.GFCosInfo;
import org.verapdf.gf.model.impl.sa.GFSAPDFDocument;
import org.verapdf.parser.PDFFlavour;
import org.verapdf.pd.PDDocument;
import org.verapdf.tools.StaticResources;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.SemanticTextNode;
import org.verapdf.wcag.algorithms.entities.content.ImageChunk;
import org.verapdf.wcag.algorithms.entities.content.LineChunk;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.entities.tables.TableBordersCollection;
import org.verapdf.wcag.algorithms.semanticalgorithms.consumers.LinesPreprocessingConsumer;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;
import org.verapdf.xmp.containers.StaticXmpCoreContainers;

import org.opendataloader.pdf.exceptions.InvalidPdfFileException;
import org.opendataloader.pdf.exceptions.TempDirectoryNotWritableException;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Main processor for PDF document analysis and output generation.
 * Coordinates the extraction, processing, and generation of various output formats.
 */
public class DocumentProcessor {
    private static final Logger LOGGER = Logger.getLogger(DocumentProcessor.class.getCanonicalName());

    /**
     * How long {@link #shutdownPool} waits for page workers to finish before
     * interrupting them. On the normal path every task has already been awaited
     * via Future.get(), so termination is immediate and this budget is never
     * touched; it only bounds the error path, where a task may still be running
     * when another one has already thrown.
     */
    private static final long POOL_SHUTDOWN_TIMEOUT_SECONDS = 30;

    /**
     * Releases PDF resources to prevent file locks and memory leaks.
     * - Closes PDDocument to free OS file handles (required for file deletion)
     * - Clears static containers to remove lingering references
     * Should always be called in a finally block.
     */
    private static void closePdfResources() {
        clearCleanupStep("PDDocument", () -> {
            PDDocument document = StaticResources.getDocument();
            if (document != null) {
                document.close();
            }
        });
        clearCleanupStep("ImagesUtils", StaticContainers::closeImagesUtils);
        // After the document is closed: Windows refuses to delete open files.
        clearCleanupStep("RepairedCopy", DocumentProcessor::deleteRepairedCopy);

        clearCleanupStep("StaticResources", StaticResources::clear);
        clearCleanupStep("StaticContainers", () -> StaticContainers.updateContainers(null));
        clearCleanupStep(
            "GFStaticContainers",
            org.verapdf.gf.model.impl.containers.StaticContainers::clearAllContainers
        );
        clearCleanupStep("StaticLayoutContainers", StaticLayoutContainers::clearContainers);
        clearCleanupStep("StaticStorages", StaticStorages::clearAllContainers);
        clearCleanupStep("StaticCoreContainers", StaticCoreContainers::clearAllContainers);
        clearCleanupStep("StaticXmpCoreContainers", StaticXmpCoreContainers::clearAllContainers);
    }

    /**
     * Executes a cleanup step safely without interrupting subsequent steps.
     *
     * Each cleanup action is isolated so that a failure in one step
     * does not prevent the remaining cleanup operations from running.
     * Errors are logged for debugging purposes.
     */
    private static void clearCleanupStep(String name, Runnable cleanup) {
        try {
            cleanup.run();
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Error clearing " + name);
        }
    }

    /**
     * Processes a PDF file and generates the configured outputs.
     *
     * @param inputPdfName the path to the input PDF file
     * @param config the configuration settings
     * @throws IOException if unable to process the file
     */
    public static void processFile(String inputPdfName, Config config) throws IOException {
        processFileWithResult(inputPdfName, config);
    }

    /**
     * Processes a PDF file and returns a {@link ProcessingResult} containing
     * metadata collected during processing (e.g., hybrid server timings).
     *
     * @param inputPdfName the path to the input PDF file
     * @param config the configuration settings
     * @return processing result with optional metadata
     * @throws IOException if unable to process the file
     */
    public static ProcessingResult processFileWithResult(String inputPdfName, Config config) throws IOException {
        try {
            // Phase 1: Extract
            ExtractionResult extraction = extractContents(inputPdfName, config);

            // Phase 2: Output (JSON/MD/HTML/PDF/Text)
            long t0 = System.nanoTime();
            generateOutputs(inputPdfName, extraction.getContents(), config, extraction.getElementMetadata());
            long outputNs = System.nanoTime() - t0;

            return new ProcessingResult(extraction.getHybridTimings(), extraction.getExtractionNs(), outputNs);
        } finally {
            // Always release resources, even if processing threw. closePdfResources
            // logs and swallows per-step failures so cleanup cannot mask the original
            // processing exception.
            closePdfResources();
        }
    }

    /**
     * Run the extraction pipeline only (preprocessing + content extraction + sanitization).
     * Does not generate any output files. The returned {@link ExtractionResult} can be
     * passed to {@link org.opendataloader.pdf.api.AutoTagger} or used to generate
     * specific output formats.
     *
     * <p>Structured processing (headings, lists, tables, captions) is always enabled
     * because auto-tagging and all structured output formats depend on it.
     *
     * @param inputPdfName path to the input PDF file
     * @param config       configuration
     * @return extraction result with contents and timing metadata
     */
    public static ExtractionResult extractContents(String inputPdfName, Config config) throws IOException {
        long t0 = System.nanoTime();
        preprocessing(inputPdfName, config);
        calculateDocumentInfo();
        Set<Integer> pagesToProcess = getValidPageNumbers(config);
        List<List<IObject>> contents;
        if (StaticLayoutContainers.isUseStructTree()) {
            if (config.isHybridEnabled()) {
                // Counterpart to the "no structure tree" warning emitted in preprocessing():
                // here the struct-tree path wins, so the hybrid backend is never called.
                // Warn at this branch (where precedence is resolved) instead of silently
                // dropping the hybrid request (#633).
                LOGGER.log(Level.WARNING, "Both --use-struct-tree and --hybrid were set on a tagged PDF. "
                    + "The structure tree takes precedence, so the hybrid backend was NOT called. "
                    + "A well-tagged PDF already carries reading order and structure; "
                    + "drop --use-struct-tree if you want the hybrid backend instead.");
            }
            contents = TaggedDocumentProcessor.processDocument(inputPdfName, config, pagesToProcess);
        } else if (config.isHybridEnabled()) {
            contents = HybridDocumentProcessor.processDocument(inputPdfName, config, pagesToProcess);
        } else {
            contents = processDocument(inputPdfName, config, pagesToProcess);
        }
        sortContents(contents, config);
        ContentSanitizer contentSanitizer = new ContentSanitizer(config.getFilterConfig().getFilterRules(),
            config.getFilterConfig().isFilterSensitiveData());
        contentSanitizer.sanitizeContents(contents);
        long extractionNs = System.nanoTime() - t0;

        // Re-key metadata by actual IObject IDs in contents.
        // After enrichment, IObject recognizedStructureIds may differ from transformer-assigned IDs.
        // Match metadata to IObjects by bbox proximity.
        Map<Long, ElementMetadata> rawMetadata = HybridDocumentProcessor.getLastElementMetadata();
        Map<Long, ElementMetadata> remappedMetadata = remapMetadataToContents(rawMetadata, contents);

        return new ExtractionResult(contents, extractionNs, HybridDocumentProcessor.getLastHybridTimings(),
            remappedMetadata);
    }

    /**
     * Validates and filters page numbers from config against actual document pages.
     * Logs warnings for pages that don't exist in the document.
     *
     * @param config the configuration containing page selection
     * @return Set of valid 0-indexed page numbers to process, or null for all pages
     */
    private static Set<Integer> getValidPageNumbers(Config config) {
        List<Integer> requestedPages = config.getPageNumbers();
        if (requestedPages.isEmpty()) {
            return null; // null means process all pages
        }

        int totalPages = StaticContainers.getDocument().getNumberOfPages();
        Set<Integer> validPages = new LinkedHashSet<>();
        List<Integer> invalidPages = new ArrayList<>();

        for (Integer page : requestedPages) {
            int zeroIndexed = page - 1; // Convert 1-based to 0-based
            if (zeroIndexed >= 0 && zeroIndexed < totalPages) {
                validPages.add(zeroIndexed);
            } else {
                invalidPages.add(page);
            }
        }

        if (!invalidPages.isEmpty()) {
            LOGGER.log(Level.WARNING,
                "Requested pages {0} do not exist in document (total pages: {1}). Processing only existing pages: {2}",
                new Object[]{invalidPages, totalPages,
                    validPages.stream().map(p -> p + 1).collect(Collectors.toList())});
        }

        if (validPages.isEmpty()) {
            LOGGER.log(Level.WARNING,
                "No valid pages to process. Document has {0} pages but requested: {1}",
                new Object[]{totalPages, requestedPages});
        }

        return validPages;
    }

    @SuppressWarnings("unchecked")
    private static List<List<IObject>> processDocument(String inputPdfName, Config config, Set<Integer> pagesToProcess) throws IOException {
        int totalPages = StaticContainers.getDocument().getNumberOfPages();
        List<List<IObject>> contents = new ArrayList<>(Collections.nCopies(totalPages, null));

        // Capture ALL ThreadLocal state from main thread for propagation to workers
        final var document = StaticContainers.getDocument();
        final var pdDocument = StaticResources.getDocument();
        final var tableBordersCollection = StaticContainers.getTableBordersCollection();
        final var accumulatedNodeMapper = StaticContainers.getAccumulatedNodeMapper();
        final var objectKeyMapper = StaticContainers.getObjectKeyMapper();
        final var linesCollection = StaticContainers.getLinesCollection();
        final boolean keepLineBreaks = StaticContainers.isKeepLineBreaks();
        final boolean isDataLoader = StaticContainers.isDataLoader();
        final var isIgnoreCharsWithoutUnicode = StaticContainers.getIsIgnoreCharactersWithoutUnicode();
        final var textLineSpaceRatio = StaticContainers.getTextLineSpaceRatio();
        // Not inputPdfName/config: preprocessing may have swapped in a
        // repaired copy, and workers must reopen the bytes veraPDF parsed.
        final String parsedFileName = StaticContainers.getFileName();
        final String parsedPassword = StaticContainers.getPassword();

        // Capture StaticLayoutContainers state (shared mutable — synchronized list for headings)
        final var headings = StaticLayoutContainers.getHeadings();
        final long contentId = StaticLayoutContainers.getCurrentContentId();
        final boolean useStructTree = StaticLayoutContainers.isUseStructTree();
        final var embeddedImageBytesMap = StaticLayoutContainers.getEmbeddedImageBytesMap();

        // Runnable that propagates ThreadLocal state to the current (worker) thread
        final Runnable propagateState = () -> {
            StaticResources.setDocument(pdDocument);
            // veraPDF StaticContainers
            StaticContainers.setDocument(document);
            StaticContainers.setTableBordersCollection(tableBordersCollection);
            StaticContainers.setAccumulatedNodeMapper(accumulatedNodeMapper);
            StaticContainers.setObjectKeyMapper(objectKeyMapper);
            StaticContainers.setLinesCollection(linesCollection);
            StaticContainers.setKeepLineBreaks(keepLineBreaks);
            StaticContainers.setIsDataLoader(isDataLoader);
            StaticContainers.setIsIgnoreCharactersWithoutUnicode(isIgnoreCharsWithoutUnicode);
            StaticContainers.setFileName(parsedFileName);
            StaticContainers.setPassword(parsedPassword);
            // Project StaticLayoutContainers — share the same headings list across workers
            StaticLayoutContainers.setHeadings(headings);
            StaticLayoutContainers.setCurrentContentId(contentId);
            StaticLayoutContainers.setIsUseStructTree(useStructTree);
            StaticLayoutContainers.setEmbeddedImageBytesMap(embeddedImageBytesMap);
            if (textLineSpaceRatio != null) {
                StaticContainers.setTextLineSpaceRatio(textLineSpaceRatio);
            }
        };

        // Pre-fetch all page artifacts on main thread (document access is ThreadLocal)
        List<?>[] pageArtifacts = new List<?>[totalPages];
        for (int i = 0; i < totalPages; i++) {
            pageArtifacts[i] = document.getArtifacts(i);
        }
        if (config.getFilterConfig().isFilterOutOfPage()) {
            ClippedTextFilter.filter(getParsedPdfPath(inputPdfName), parsedPassword, pageArtifacts, pagesToProcess);
        }
        // /StrikeOut annotations are read here for the same reason.
        final List<List<BoundingBox>> strikeOutAreas = config.isDetectStrikethrough()
            ? TextDecorationProcessor.collectStrikeOutAreas(pdDocument, totalPages)
            : null;

        int parallelism = config.getThreads();
        ForkJoinPool pool = new ForkJoinPool(parallelism);
        int pagesToProcessCount = (pagesToProcess != null) ? pagesToProcess.size() : totalPages;
        LOGGER.log(Level.INFO, "Processing {0} pages with {1} threads", new Object[]{pagesToProcessCount, parallelism});

        try {
            // Loop 1: ContentFilter per-page (largest bottleneck)
            pool.submit(() ->
                IntStream.range(0, totalPages).parallel().forEach(pageNumber -> {
                    try {
                        propagateState.run();
                        if (shouldProcessPage(pageNumber, pagesToProcess)) {
                            List<IObject> pageContents = ContentFilterProcessor.getFilteredContents(inputPdfName,
                                (List) pageArtifacts[pageNumber], pageNumber, config, true);
                            contents.set(pageNumber, pageContents);
                        } else {
                            contents.set(pageNumber, new ArrayList<>());
                        }
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                })
            ).get();

            // Recover split words and names first. Then pool the remaining glyphs
            // across selected pages before replacing anything with a fallback.
            SmallCapRecovery.recover(getParsedPdfPath(inputPdfName), parsedPassword, contents);
            LigatureEvidence.recover(contents);
            TextProcessor.replaceUndefinedCharactersInDocument(contents, config.getReplaceInvalidChars());
            TextProcessor.replaceSymbolFontBullets(contents);
            TextProcessor.expandLigatureCharacters(contents);
            for (List<IObject> pageContents : contents) {
                if (pageContents != null) {
                    TextProcessor.mergeImageTiles(pageContents);
                }
            }

            // Hidden text detection: sequential post-processing (requires ContrastRatioConsumer
            // which renders PDF pages — not safe to parallelize due to per-thread PDF file I/O)
            if (config.getFilterConfig().isFilterHiddenText()) {
                for (int pageNumber = 0; pageNumber < totalPages; pageNumber++) {
                    if (shouldProcessPage(pageNumber, pagesToProcess)) {
                        List<IObject> pageContents = HiddenTextProcessor.findHiddenText(contents.get(pageNumber), true);
                        contents.set(pageNumber, pageContents);
                    }
                }
            }

            warnAboutImageOnlyPages(contents, pagesToProcess);
            PageGraphicsProcessor.process(contents, config);

            // Structured processing is always enabled — auto-tagging needs headings,
            // lists, tables, and captions regardless of output format flags.
            boolean structured = true;

            // RuledTableProcessor / ClusterTableProcessor: whole-document (must be sequential).
            // Rule-framed tables go first: they are border-based, so they belong to the
            // default method too, and cluster tables that overlap them are then skipped.
            if (structured) {
                new RuledTableProcessor().processTables(contents);
            }
            if (structured && config.isClusterTableMethod()) {
                new ClusterTableProcessor().processTables(contents);
            }
            if (structured) {
                new AlignedGridTableProcessor().processTables(contents);
            }

            // Loop 2: TableBorder + TextLine per-page
            pool.submit(() ->
                IntStream.range(0, totalPages).parallel().forEach(pageNumber -> {
                    if (!shouldProcessPage(pageNumber, pagesToProcess)) {
                        return;
                    }
                    propagateState.run();
                    List<IObject> pageContents = contents.get(pageNumber);
                    if (structured) {
                        TextDecorationProcessor.processStrikethroughAndUnderlinedText(pageContents, pageNumber,
                            config.isDetectStrikethrough(),
                            strikeOutAreas != null ? strikeOutAreas.get(pageNumber) : Collections.emptyList());
                        pageContents = TableBorderProcessor.processTableBorders(pageContents, pageNumber);
                        XYCutPlusPlusSorter.keepLinesOfLineArt(pageContents);
                        pageContents = pageContents.stream().filter(x -> !(x instanceof LineChunk)).collect(Collectors.toList());
                        pageContents = SpecialTableProcessor.detectSpecialTables(pageContents);
                    }
                    pageContents = TextLineProcessor.processTextLines(pageContents);
                    TextLineProcessor.restoreSymbolBullets(pageContents);
                    TextLineProcessor.removeClippedDescenders(pageContents);
                    contents.set(pageNumber, pageContents);
                })
            ).get();

            if (structured) {
                // Cross-page operations (must be sequential)
                HeaderFooterProcessor.processHeadersAndFooters(contents, false);
                // Pull margin content out of raw TextLines before ListProcessor.processLists
                // gets to them below - it groups list-shaped text (including a column of
                // bare footnote/endnote reference markers with no body text of their own)
                // before paragraphs even exist, which is too early for the paragraph-level
                // MarginAnnotationProcessor pass in Loop 3 to help. Runs after header/footer
                // detection above so a genuine running-head page number gets that pass's more
                // reliable repeats-across-pages check first. See MarginAnnotationProcessor.
                for (int pageNumber = 0; pageNumber < totalPages; pageNumber++) {
                    if (shouldProcessPage(pageNumber, pagesToProcess)) {
                        MarginAnnotationProcessor.Extraction extraction =
                                MarginAnnotationProcessor.extractMarginAnnotationsFromTextLines(contents.get(pageNumber));
                        List<IObject> pageContents = extraction.remaining;
                        pageContents.addAll(extraction.annotations);
                        contents.set(pageNumber, pageContents);
                    }
                }
                // TOC detection is temporarily disabled. It is not yet complete:
                //  - the heuristic has heavy false positives (any line ending in a
                //    bare number is treated as a TOC item), so it can restructure
                //    ordinary body content;
                //  - it never resolves a TOCI target (destination), so the tagged
                //    struct tree cannot emit a valid /Ref and the output is not a
                //    conformant table of contents (PDF/UA-2 clause 8.2.5.8.1).
                // Re-enable once detection precision and target resolution are in
                // place. (Remaining hardening is tracked in the internal tasks tracker.)
                // new TableOfContentsProcessor().processTableOfContents(contents);
                contents.replaceAll(pageContents -> pageContents == null ? null : PlainListProcessor.process(pageContents));
                TitledListingProcessor.process(contents);
                DrawnBulletProcessor.process(contents);
                ListProcessor.processLists(contents, false);
            }

            // Loop 3: Paragraph + Heading per-page (always need ParagraphProcessor for text output)
            pool.submit(() ->
                IntStream.range(0, totalPages).parallel().forEach(pageNumber -> {
                    if (!shouldProcessPage(pageNumber, pagesToProcess)) {
                        return;
                    }
                    propagateState.run();
                    List<IObject> pageContents = contents.get(pageNumber);
                    pageContents = ParagraphProcessor.processParagraphs(pageContents);
                    pageContents = DropCapProcessor.processDropCaps(pageContents);
                    if (structured) {
                        // Pull margin callouts/leader-line markers out before list and
                        // heading detection get a chance to absorb them - both key off
                        // text shape alone and would otherwise happily fold "1st point
                        // of refutation..." into a body list, or turn a bare connector
                        // digit into an orphan one-item list. See MarginAnnotationProcessor.
                        MarginAnnotationProcessor.Extraction extraction =
                                MarginAnnotationProcessor.extractMarginAnnotations(pageContents);
                        pageContents = extraction.remaining;
                        pageContents = ListProcessor.processListsFromTextNodes(pageContents);
                        HeadingProcessor.processHeadings(pageContents, false);
                        pageContents = ContentsListProcessor.processContentsLists(pageContents);
                        pageContents.addAll(extraction.annotations);
                    }
                    contents.set(pageNumber, pageContents);
                })
            ).get();

            if (structured) {
                HeadingStructureProcessor.promoteLabelSeries(contents);
                HeadingStructureProcessor.mergeChapterNumbersAndRepairSpacing(contents);
                PageFurnitureProcessor.processPageFurniture(contents);
            }

            // Sequential ID assignment (must be in page order, before CaptionProcessor)
            for (int pageNumber = 0; pageNumber < totalPages; pageNumber++) {
                if (shouldProcessPage(pageNumber, pagesToProcess)) {
                    // Tagged output needs each original XObject's stream identity.
                    if (!config.isGenerateTaggedPDF()) {
                        CaptionProcessor.mergeFigureTiles(contents.get(pageNumber));
                    }
                    setIDs(contents.get(pageNumber));
                }
            }

            // Caption detection runs after setIDs so that recognizedStructureId is available
            // for linking captions to figures/tables
            if (structured) {
                for (int pageNumber = 0; pageNumber < totalPages; pageNumber++) {
                    if (shouldProcessPage(pageNumber, pagesToProcess)) {
                        CaptionProcessor.processCaptions(contents.get(pageNumber));
                    }
                }
            }

            if (structured) {
                // Cross-page post-processing (must be sequential)
                ListProcessor.checkNeighborLists(contents);
                TableBorderProcessor.checkNeighborTables(contents);
                HeadingProcessor.detectHeadingsLevels(contents);
                HeadingStructureProcessor.relevelHeadings(contents);
                LevelProcessor.detectLevels(contents);
            }
        } catch (Exception e) {
            throw new IOException("Parallel page processing failed", e);
        } finally {
            shutdownPool(pool);
        }
        return contents;
    }

    /**
     * Shuts the per-document page pool down and waits for its workers to die.
     *
     * <p>{@code shutdown()} on its own only *initiates* termination and returns
     * at once, so processFile used to return while its workers were still alive.
     * That matters because {@code propagateState} copies this document's state
     * into every worker's ThreadLocals — the PDDocument that closePdfResources()
     * has just closed, the shared headings list, the embedded-image byte map —
     * and a ThreadLocalMap is only released when its thread dies. Since the pool
     * is created per document and never reused, waiting for termination here is
     * what actually drops those references, and is why there is no separate
     * per-worker cleanup: a worker's ThreadLocals cannot be reached from another
     * thread, but they die with it.
     *
     * <p>Package-private so the shutdown contract can be tested on its own.
     *
     * @param pool the pool to terminate
     */
    static void shutdownPool(ForkJoinPool pool) {
        pool.shutdown();
        try {
            if (!pool.awaitTermination(POOL_SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                LOGGER.log(Level.WARNING,
                    "Page processing workers did not finish within {0}s; interrupting them.",
                    POOL_SHUTDOWN_TIMEOUT_SECONDS);
                pool.shutdownNow();
            }
        } catch (InterruptedException e) {
            // Abandon the wait, but never swallow the interrupt: a CLI being
            // cancelled or an embedding server shutting down still has to see it.
            pool.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Checks if a page should be processed based on the filter.
     *
     * @param pageNumber 0-indexed page number
     * @param pagesToProcess set of valid page numbers to process, or null for all pages
     * @return true if the page should be processed
     */
    /**
     * Filters ElementMetadata down to entries whose transformer-assigned ID still
     * matches an IObject in the post-enrichment contents. This is deliberately
     * ID-based (not positional): sorting, filtering, and enrichment can reorder
     * or drop IObjects, so positional matching would attach the wrong
     * confidence/source label to an element. IObjects whose ID was rewritten
     * during enrichment simply lose their metadata — preferable to a wrong one.
     */
    private static Map<Long, ElementMetadata> remapMetadataToContents(
            Map<Long, ElementMetadata> rawMetadata, List<List<IObject>> contents) {
        if (rawMetadata == null || rawMetadata.isEmpty()) return Collections.emptyMap();

        Map<Long, ElementMetadata> remapped = new LinkedHashMap<>();
        for (List<IObject> pageContents : contents) {
            for (IObject obj : pageContents) {
                collectMetadata(obj, rawMetadata, remapped);
            }
        }
        return remapped;
    }

    /**
     * Walks an IObject tree and copies any metadata entry keyed by its
     * recognized structure id into {@code remapped}. Containers like
     * {@code ListItem} hold their own children via {@code getContents()}, so
     * a shallow iteration over the top-level page list would miss nested
     * images / pictures — their metadata (ai_score, source label, caption)
     * would silently disappear from the JSON output. We recurse through the
     * containers we actually emit at this level (lists, tables, headers,
     * footers); leaf nodes terminate naturally.
     */
    private static void collectMetadata(IObject obj,
            Map<Long, ElementMetadata> rawMetadata,
            Map<Long, ElementMetadata> remapped) {
        if (obj == null) return;
        Long id = obj.getRecognizedStructureId();
        if (id != null && id != 0L) {
            ElementMetadata meta = rawMetadata.get(id);
            if (meta != null) {
                remapped.put(id, meta);
            }
        }
        // Recurse into every container the JSON serializers walk. This keeps
        // the metadata visibility surface aligned with the serialized tree —
        // any image / picture / heading that ends up in the JSON output also
        // gets its ElementMetadata copied through. Add new container types
        // here when their serializer descends into child IObjects.
        if (obj instanceof org.verapdf.wcag.algorithms.entities.lists.ListItem) {
            for (IObject child : ((org.verapdf.wcag.algorithms.entities.lists.ListItem) obj).getContents()) {
                collectMetadata(child, rawMetadata, remapped);
            }
        } else if (obj instanceof org.verapdf.wcag.algorithms.entities.lists.PDFList) {
            for (org.verapdf.wcag.algorithms.entities.lists.ListItem item :
                    ((org.verapdf.wcag.algorithms.entities.lists.PDFList) obj).getListItems()) {
                collectMetadata(item, rawMetadata, remapped);
            }
        } else if (obj instanceof org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder) {
            org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder table =
                (org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder) obj;
            if (table.isTextBlock()) {
                // Text-block tables serialize as a single anonymous cell. Recurse
                // through the cell IObject itself so its own structureId metadata
                // is captured alongside the children — going straight to
                // getContents() would skip the cell-level entry.
                org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderCell cell = table.getCell(0, 0);
                if (cell != null) {
                    collectMetadata(cell, rawMetadata, remapped);
                }
            } else {
                for (org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderRow row : table.getRows()) {
                    for (org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderCell cell : row.getCells()) {
                        collectMetadata(cell, rawMetadata, remapped);
                    }
                }
            }
        } else if (obj instanceof org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderCell) {
            for (IObject child : ((org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderCell) obj).getContents()) {
                collectMetadata(child, rawMetadata, remapped);
            }
        } else if (obj instanceof org.verapdf.wcag.algorithms.entities.SemanticHeaderOrFooter) {
            for (IObject child : ((org.verapdf.wcag.algorithms.entities.SemanticHeaderOrFooter) obj).getContents()) {
                collectMetadata(child, rawMetadata, remapped);
            }
        }
    }

    private static boolean shouldProcessPage(int pageNumber, Set<Integer> pagesToProcess) {
        return pagesToProcess == null || pagesToProcess.contains(pageNumber);
    }

    /**
     * Writes the configured output files (JSON/MD/HTML/PDF/Text/images/tagged PDF)
     * from already-extracted contents.
     *
     * <p><strong>Internal API. Do not call directly.</strong> This method is
     * {@code public} only so the {@link org.opendataloader.pdf.api.OutputWriter}
     * facade in the {@code api} package can delegate to it. The signature
     * (notably the {@code List<List<IObject>>} and
     * {@code Map<Long, ElementMetadata>} parameters) is an implementation
     * detail and may change in any release. External callers must use
     * {@link org.opendataloader.pdf.api.OutputWriter#writeOutputs}, which is
     * the stable public API.
     */
    public static void generateOutputs(String inputPdfName, List<List<IObject>> contents, Config config,
                                           Map<Long, ElementMetadata> elementMetadata) throws IOException {
        // Stdout mode: write primary format to stdout, skip file I/O
        if (config.isOutputStdout()) {
            java.io.Writer stdoutWriter = new java.io.BufferedWriter(
                new java.io.OutputStreamWriter(System.out, java.nio.charset.StandardCharsets.UTF_8));
            if (config.isGenerateText()) {
                TextGenerator textGenerator = new TextGenerator(stdoutWriter, config);
                textGenerator.writeToText(contents);
                stdoutWriter.flush();
            } else if (config.isGenerateMarkdown()) {
                MarkdownGenerator markdownGenerator = new MarkdownGenerator(stdoutWriter, config);
                markdownGenerator.writeToMarkdown(contents);
                stdoutWriter.flush();
            }
            // JSON and HTML stdout not yet supported
            return;
        }

        File inputPDF = new File(inputPdfName);
        new File(config.getOutputFolder()).mkdirs();
        if (!config.isImageOutputOff() && (config.isGenerateHtml() || config.isGenerateMarkdown() || config.isGenerateJSON())) {
            String imagesDirectory;
            if (config.getImageDir() != null && !config.getImageDir().isEmpty()) {
                imagesDirectory = config.getImageDir();
            } else {
                String fileName = Paths.get(inputPdfName).getFileName().toString();
                imagesDirectory = config.getOutputFolder() + File.separator + FileUtils.getBaseName(fileName) + MarkdownSyntax.IMAGES_DIRECTORY_SUFFIX;
            }
            StaticLayoutContainers.setImagesDirectory(imagesDirectory);
            ImagesUtils imagesUtils = new ImagesUtils(config.getImageResolution());
            imagesUtils.write(contents);
        }
        if (config.isGenerateTaggedPDF()) {
            AutoTaggingProcessor.createTaggedPDF(inputPDF, config.getOutputFolder(),
                StaticResources.getDocument(), contents);
        }
        if (config.isGeneratePDF()) {
            PDFWriter pdfWriter = new PDFWriter();
            pdfWriter.updatePDF(inputPDF, config.getPassword(), config.getOutputFolder(), contents);
        }
        if (config.isGenerateJSON()) {
            JsonWriter.writeToJson(inputPDF, config.getOutputFolder(), contents, elementMetadata,
                    null, config.isIncludeHeaderFooter());
        }
        if (config.isGenerateMarkdown()) {
            try (MarkdownGenerator markdownGenerator = MarkdownGeneratorFactory.getMarkdownGenerator(inputPDF,
                config)) {
                markdownGenerator.writeToMarkdown(contents);
            }
        }
        if (config.isGenerateHtml()) {
            try (HtmlGenerator htmlGenerator = HtmlGeneratorFactory.getHtmlGenerator(inputPDF, config)) {
                htmlGenerator.writeToHtml(contents);
            }
        }
        if (config.isGenerateText()) {
            try (TextGenerator textGenerator = new TextGenerator(inputPDF, config)) {
                textGenerator.writeToText(contents);
            }
        }
        if (config.isZipOutput()) {
            writeZip(inputPdfName, config);
        }
    }

    /**
     * Packs this document's output files - every file in the output folder named after
     * the input ("book.md", "book.json", ...) and the default images folder
     * ("book_images/") - into "book.zip", so a converted book with its figures can be
     * handed on as one file. A custom {@code --image-dir} is shared between documents and
     * is left out.
     */
    static void writeZip(String inputPdfName, Config config) throws IOException {
        String baseName = FileUtils.getBaseName(Paths.get(inputPdfName).getFileName().toString());
        java.nio.file.Path outputFolder = Paths.get(config.getOutputFolder());
        java.nio.file.Path zipPath = outputFolder.resolve(baseName + ".zip");
        List<java.nio.file.Path> entries = new ArrayList<>();
        try (java.util.stream.Stream<java.nio.file.Path> files = java.nio.file.Files.list(outputFolder)) {
            files.filter(path -> {
                String name = path.getFileName().toString();
                return java.nio.file.Files.isRegularFile(path) && !path.equals(zipPath)
                        && name.startsWith(baseName + ".") && !name.endsWith(".zip");
            }).sorted().forEach(entries::add);
        }
        java.nio.file.Path imagesFolder = outputFolder.resolve(baseName + MarkdownSyntax.IMAGES_DIRECTORY_SUFFIX);
        if (java.nio.file.Files.isDirectory(imagesFolder)) {
            try (java.util.stream.Stream<java.nio.file.Path> images = java.nio.file.Files.walk(imagesFolder)) {
                images.filter(java.nio.file.Files::isRegularFile).sorted().forEach(entries::add);
            }
        }
        try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(
                java.nio.file.Files.newOutputStream(zipPath))) {
            for (java.nio.file.Path entry : entries) {
                zip.putNextEntry(new java.util.zip.ZipEntry(
                        outputFolder.relativize(entry).toString().replace(File.separatorChar, '/')));
                java.nio.file.Files.copy(entry, zip);
                zip.closeEntry();
            }
        }
        LOGGER.log(Level.INFO, "Created {0}", zipPath);
    }

    /**
     * Performs preprocessing on a PDF document.
     * Initializes static containers and parses the document structure.
     *
     * @param pdfName the path to the PDF file
     * @param config the configuration settings
     * @throws IOException if unable to read the PDF file, or if the JVM
     *         temporary directory is not writable
     */
    public static void preprocessing(String pdfName, Config config) throws IOException {
        LOGGER.log(Level.INFO, () -> "File name: " + pdfName);
        validateTempDirWritable();
        validatePdfMagicNumber(pdfName);
        updateStaticContainers(config);
        deleteRepairedCopy();
        PDDocument pdDocument;
        String parsedPdfName = pdfName;
        try {
            pdDocument = new PDDocument(pdfName);
        } catch (InvalidPasswordException pw) {
            // Encrypted PDFs are not a content-validity failure — let the
            // password-handling branch in callers (e.g. CLIMain) take over.
            throw pw;
        } catch (IOException | RuntimeException cause) {
            // Magic number was present, so the user expected a real PDF, but
            // veraPDF could not parse the document (stale or missing xref,
            // bad startxref, bytes after %%EOF, truncated download). veraPDF
            // is a validator and never reconstructs; try a lenient rebuild
            // before giving up. RuntimeException is included because some
            // xref failures surface as IllegalArgumentException from seek().
            PdfRepairer.Result repaired = tryRepair(pdfName, config.getPassword(), cause);
            try {
                pdDocument = new PDDocument(repaired.getPath().toString());
            } catch (IOException | RuntimeException second) {
                repaired.delete();
                cause.addSuppressed(second);
                throw invalidPdf(pdfName, cause);
            }
            REPAIRED_COPY.set(repaired);
            parsedPdfName = repaired.getPath().toString();
            LOGGER.log(Level.WARNING, () -> "'" + displayName(pdfName) + "' has a damaged file structure ("
                + cause.getMessage() + "); extracted from a repaired copy.");
        }
        StaticResources.setDocument(pdDocument);
        GFSAPDFDocument document = new GFSAPDFDocument(pdDocument);
//        org.verapdf.gf.model.impl.containers.StaticContainers.setFlavour(Collections.singletonList(PDFAFlavour.WCAG_2_2));
        StaticResources.setFlavour(Collections.singletonList(Objects.equals(pdDocument.getVersion(), 2.0F) ?
            PDFFlavour.WCAG_2_2_PDF_2_0_HUMAN : PDFFlavour.WCAG_2_2_HUMAN));
        StaticStorages.setIsFilterInvisibleLayers(config.getFilterConfig().isFilterHiddenOCG());
        StaticContainers.setDocument(document);
        if (config.isUseStructTree()) {
            document.parseStructureTreeRoot();
            if (document.getTree() != null) {
                StaticLayoutContainers.setIsUseStructTree(true);
            } else {
                StaticLayoutContainers.setIsUseStructTree(false);
                LOGGER.log(Level.WARNING, "The document has no structure tree. The 'use-struct-tree' option will be ignored.");
            }
        }
        // Consumers that reopen the file (page rendering for images and
        // hidden-text detection) must read the same bytes veraPDF parsed.
        StaticContainers.setFileName(parsedPdfName);
        StaticContainers.setPassword(REPAIRED_COPY.get() != null ? null : config.getPassword());
        StaticContainers.setIsDataLoader(true);
        StaticContainers.setIsIgnoreCharactersWithoutUnicode(false);
        StaticResources.setIsFontProgramsParsing(true);
        StaticStorages.setIsIgnoreMCIDs(!StaticLayoutContainers.isUseStructTree());
        StaticStorages.setIsAddSpacesBetweenTextPieces(true);
        Double textLineSpaceRatio = config.getSpaceRatio();
        if (textLineSpaceRatio != null) {
            StaticContainers.setTextLineSpaceRatio(textLineSpaceRatio);
        }
        document.parseChunks();
        RuleSegmentMerger.mergeSegments(StaticContainers.getLinesCollection(), document.getNumberOfPages());
        LinesPreprocessingConsumer linesPreprocessingConsumer = new LinesPreprocessingConsumer();
        linesPreprocessingConsumer.findTableBorders();
        StaticContainers.setTableBordersCollection(new TableBordersCollection(linesPreprocessingConsumer.getTableBorders()));
    }

    /**
     * Logs a warning when pages carry images but no extractable text — a
     * scanned or image-only document. Without OCR such pages come out as a
     * bare image reference, which otherwise looks like a silent extraction
     * failure. Runs on the filtered raw content, before any structuring.
     *
     * @param contents       per-page filtered contents
     * @param pagesToProcess the selected pages, or {@code null} for all
     * @return the 1-based numbers of the image-only pages
     */
    static List<Integer> warnAboutImageOnlyPages(List<List<IObject>> contents, Set<Integer> pagesToProcess) {
        List<Integer> imageOnlyPages = new ArrayList<>();
        int processedPages = 0;
        for (int pageNumber = 0; pageNumber < contents.size(); pageNumber++) {
            List<IObject> pageContents = contents.get(pageNumber);
            if (!shouldProcessPage(pageNumber, pagesToProcess) || pageContents == null) {
                continue;
            }
            processedPages++;
            boolean hasImage = false;
            boolean hasText = false;
            for (IObject content : pageContents) {
                if (content instanceof ImageChunk) {
                    hasImage = true;
                } else if (content instanceof TextChunk && !((TextChunk) content).isEmpty()
                        && !((TextChunk) content).isWhiteSpaceChunk()) {
                    hasText = true;
                    break;
                }
            }
            if (hasImage && !hasText) {
                imageOnlyPages.add(pageNumber + 1);
            }
        }
        if (!imageOnlyPages.isEmpty()) {
            String which = imageOnlyPages.size() == processedPages ? "All " + processedPages + " page(s)"
                : imageOnlyPages.size() + " of " + processedPages + " page(s) " + abbreviate(imageOnlyPages);
            LOGGER.log(Level.WARNING, which + " contain images but no extractable text (scanned or image-only). "
                + "Text on them needs OCR: start the hybrid backend (opendataloader-pdf-hybrid, "
                + "with --ocr-lang for the document's languages, e.g. "
                + "--ocr-engine tesseract --ocr-lang vie,eng for Vietnamese) "
                + "and convert with --hybrid docling-fast.");
        }
        return imageOnlyPages;
    }

    private static String abbreviate(List<Integer> pages) {
        int shown = Math.min(pages.size(), 10);
        String list = pages.subList(0, shown).stream().map(String::valueOf).collect(Collectors.joining(", "));
        return (pages.size() == 1 ? "(page " : "(pages ") + list + (pages.size() > shown ? ", ..." : "") + ")";
    }

    /**
     * Repaired temporary copy of the PDF currently being processed on this
     * thread, if veraPDF could not parse the original. Only the calling
     * thread opens and closes documents, so worker threads never read it.
     */
    private static final ThreadLocal<PdfRepairer.Result> REPAIRED_COPY = new ThreadLocal<>();

    /**
     * Whether the document being processed came from an encrypted file that
     * was decrypted into a repaired copy. Encryption-specific policy (such
     * as refusing tagged-PDF output) must consult this, because the copy
     * itself no longer carries an /Encrypt dictionary.
     *
     * @return true if the source of the current document was encrypted
     */
    public static boolean isRepairedFromEncryptedSource() {
        PdfRepairer.Result repaired = REPAIRED_COPY.get();
        return repaired != null && repaired.wasEncrypted();
    }

    /**
     * Returns the file the current document was actually parsed from: the
     * repaired temporary copy if the original needed repair, otherwise
     * {@code inputPdfName}. Only meaningful on the thread that called
     * {@link #preprocessing}.
     *
     * @param inputPdfName the original input path
     * @return the path to read the document's bytes from
     */
    public static String getParsedPdfPath(String inputPdfName) {
        PdfRepairer.Result repaired = REPAIRED_COPY.get();
        return repaired != null ? repaired.getPath().toString() : inputPdfName;
    }

    private static PdfRepairer.Result tryRepair(String pdfName, String password, Exception cause)
            throws IOException {
        try {
            return PdfRepairer.repair(Path.of(pdfName), password);
        } catch (org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException pw) {
            // Damaged AND encrypted: report the password problem, which is the
            // one the user can act on.
            throw new InvalidPasswordException(pw.getMessage());
        } catch (IOException | RuntimeException repairFailure) {
            cause.addSuppressed(repairFailure);
            throw invalidPdf(pdfName, cause);
        }
    }

    private static InvalidPdfFileException invalidPdf(String pdfName, Exception cause) {
        return new InvalidPdfFileException(
            "'" + displayName(pdfName) + "' is not a valid PDF file (corrupted or truncated content).",
            cause);
    }

    private static void deleteRepairedCopy() {
        PdfRepairer.Result repaired = REPAIRED_COPY.get();
        if (repaired != null) {
            REPAIRED_COPY.remove();
            repaired.delete();
        }
    }

    /**
     * Verifies the input file contains the PDF magic number ({@code %PDF-})
     * within its first {@value #MAGIC_NUMBER_SEARCH_WINDOW} bytes.
     *
     * <p>ISO 32000-1 §7.5.2 allows the {@code %PDF-} header to appear "near
     * the beginning" of the file rather than strictly at byte 0; real-world
     * PDFs sometimes have a leading UTF-8 BOM or whitespace, and files saved
     * from mail or HTTP tools can carry a few KB of envelope headers in
     * front. Viewers accept those, so the window is generous; a header that
     * far in usually also breaks the xref offsets, which the repair path in
     * {@link #preprocessing} handles. The guard still rejects any
     * JPG/PNG/HTML/empty file, none of which contain {@code %PDF-}.
     *
     * @throws InvalidPdfFileException if the magic number is not present
     * @throws IOException if the file cannot be opened or read
     */
    private static final int MAGIC_NUMBER_SEARCH_WINDOW = 64 * 1024;

    private static void validatePdfMagicNumber(String pdfName) throws IOException {
        if (!hasPdfHeader(Path.of(pdfName))) {
            throw new InvalidPdfFileException(
                "'" + displayName(pdfName) + "' is not a valid PDF file (missing %PDF- header).");
        }
    }

    /** Shares the conversion header criterion with the batch output preflight. */
    public static boolean hasPdfHeader(Path path) throws IOException {
        try (InputStream in = Files.newInputStream(path)) {
            byte[] head = in.readNBytes(MAGIC_NUMBER_SEARCH_WINDOW);
            return indexOfBytes(head, "%PDF-".getBytes(StandardCharsets.US_ASCII)) >= 0;
        }
    }

    /**
     * Verifies the JVM temporary directory is writable.
     *
     * <p>veraPDF streams anything larger than a small in-memory threshold
     * through a temporary file: the Standard 14 font metrics embedded in the
     * jar, embedded font programs, CMaps and decoded content streams all take
     * that path. A PDF stream has no size bound while memory does, so writing
     * to disk is by design and cannot be avoided by buffering.
     *
     * <p>When the temporary directory is not writable those reads fail deep
     * inside veraPDF, where the failure is logged at {@code FINE} and
     * swallowed. Processing then continues on missing data and surfaces as an
     * unrelated {@code NullPointerException}, or — worse — completes with
     * exit code 0 while silently dropping most of the text. Failing up front
     * keeps a broken environment from being reported as a successful run.
     *
     * <p>Runs per file rather than once per JVM. The answer is not stable for
     * the lifetime of the process — {@code java.io.tmpdir} is a mutable system
     * property, and the directory itself can be remounted read-only, filled up
     * or have its permissions revoked. Caching a success would let a
     * long-running embedder latch onto a stale {@code true} and silently return
     * to the very data loss this guards against. One create-and-delete against
     * a working directory is negligible next to parsing a PDF.
     *
     * @throws TempDirectoryNotWritableException if the temporary directory
     *         cannot be written to
     */
    private static void validateTempDirWritable() throws TempDirectoryNotWritableException {
        String tempDir = System.getProperty("java.io.tmpdir");
        try {
            // Resolve java.io.tmpdir explicitly rather than calling the no-arg
            // Files.createTempFile: that one resolves the directory once when the
            // JVM starts, so it would ignore a -Djava.io.tmpdir override applied
            // later and probe a different directory than veraPDF ends up using.
            // RuntimeException covers InvalidPathException from a malformed override.
            Path probe = Files.createTempFile(Path.of(tempDir), "opendataloader-", ".probe");
            // Deleting is part of what is being verified, not just cleanup: veraPDF
            // removes its spill files, so a directory that allows creation but
            // refuses deletion (a sticky bit the process does not own, say) would
            // accumulate one file per stream. Failing here also keeps the probe
            // itself from leaking.
            Files.delete(probe);
        } catch (IOException | RuntimeException e) {
            throw new TempDirectoryNotWritableException(
                "Cannot use the temporary directory '" + tempDir + "'."
                + " PDF processing needs it to read font metrics and decode content streams."
                + " Point java.io.tmpdir or the TMPDIR environment variable at a writable"
                + " directory, or grant write access to this one.", e);
        }
    }

    /**
     * Path.getFileName() returns null for filesystem roots (e.g. {@code C:\}).
     * Fall back to the original input string in that case so the user-facing
     * error message is never empty.
     */
    private static String displayName(String pdfName) {
        Path fileName = Path.of(pdfName).getFileName();
        return fileName != null ? fileName.toString() : pdfName;
    }

    private static int indexOfBytes(byte[] haystack, byte[] needle) {
        if (needle.length == 0 || haystack.length < needle.length) {
            return -1;
        }
        int last = haystack.length - needle.length;
        outer:
        for (int i = 0; i <= last; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private static void updateStaticContainers(Config config) {
        StaticResources.clear();
        StaticContainers.updateContainers(null);
        StaticLayoutContainers.clearContainers();
        org.verapdf.gf.model.impl.containers.StaticContainers.clearAllContainers();
        StaticCoreContainers.clearAllContainers();
        StaticXmpCoreContainers.clearAllContainers();
        StaticContainers.setKeepLineBreaks(config.isKeepLineBreaks());
        StaticLayoutContainers.setCurrentContentId(1);
        StaticLayoutContainers.setEmbedImages(config.isEmbedImages());
        StaticLayoutContainers.setImageFormat(config.getImageFormat());
        StaticResources.setPassword(config.getPassword());
    }

    /**
     * Assigns unique IDs to each content object.
     *
     * @param contents the list of content objects
     */
    public static void setIDs(List<IObject> contents) {
        for (IObject object : contents) {
            object.setRecognizedStructureId(StaticLayoutContainers.incrementContentId());
        }
    }

    /**
     * Sets index values for all content objects across all pages.
     *
     * @param contents the document contents organized by page
     */
    public static void setIndexesForDocumentContents(List<List<IObject>> contents) {
        for (List<IObject> pageContents : contents) {
            setIndexesForContentsList(pageContents);
        }
    }

    /**
     * Sets index values for content objects in a list.
     *
     * @param contents the list of content objects
     */
    public static void setIndexesForContentsList(List<IObject> contents) {
        for (int index = 0; index < contents.size(); index++) {
            contents.get(index).setIndex(index);
        }
    }

    /**
     * Creates a new list with null objects removed.
     *
     * @param contents the list that may contain null objects
     * @return a new list without null objects
     */
    public static List<IObject> removeNullObjectsFromList(List<IObject> contents) {
        List<IObject> newContents = new ArrayList<>();
        for (IObject content : contents) {
            if (content != null) {
                newContents.add(content);
            }
        }
        return newContents;
    }

    private static void calculateDocumentInfo() {
        PDDocument document = StaticResources.getDocument();
        LOGGER.log(Level.INFO, () -> "Number of pages: " + document.getNumberOfPages());
        COSTrailer trailer = document.getDocument().getTrailer();
        GFCosInfo info = getInfo(trailer);
        LOGGER.log(Level.INFO, () -> "Author: " + (info.getAuthor() != null ? info.getAuthor() : info.getXMPCreator()));
        LOGGER.log(Level.INFO, () -> "Title: " + (info.getTitle() != null ? info.getTitle() : info.getXMPTitle()));
        LOGGER.log(Level.INFO, () -> "Creation date: " + (info.getCreationDate() != null ? info.getCreationDate() : info.getXMPCreateDate()));
        LOGGER.log(Level.INFO, () -> "Modification date: " + (info.getModDate() != null ? info.getModDate() : info.getXMPModifyDate()));
    }

    private static GFCosInfo getInfo(COSTrailer trailer) {
        COSObject object = trailer.getKey(ASAtom.INFO);
        return new GFCosInfo((COSDictionary) (object != null && object.getType() == COSObjType.COS_DICT ? object.getDirectBase() : COSDictionary.construct().get()));
    }

    /**
     * Gets a debug string representation of a text node.
     *
     * @param textNode the text node to describe
     * @return a string with font, size, color, and content information
     */
    public static String getContentsValueForTextNode(SemanticTextNode textNode) {
        return String.format("%s: font %s, text size %.2f, text color %s, text content \"%s\"",
                textNode.getSemanticType().getValue(), textNode.getFontName(),
                textNode.getFontSize(), Arrays.toString(TextNodeUtils.getTextColorOrDefault(textNode)),
                textNode.getValue().length() > 15 ? textNode.getValue().substring(0, 15) + "..." : textNode.getValue());
    }

    /**
     * Gets the bounding box for a page.
     *
     * @param pageNumber the page number (0-indexed)
     * @return the page bounding box, or null if not available
     */
    public static BoundingBox getPageBoundingBox(int pageNumber) {
        PDDocument document = StaticResources.getDocument();
        if (document == null) {
            return null;
        }
        double[] cropBox = document.getPage(pageNumber).getCropBox();
        if (cropBox == null) {
            return null;
        }
        return new BoundingBox(pageNumber, cropBox);
    }

    /**
     * Sorts page contents by their bounding box positions.
     *
     * @param contents the list of content objects to sort
     * @return a new sorted list of content objects
     */
    public static List<IObject> sortPageContents(List<IObject> contents) {
        if (contents == null || contents.isEmpty()) {
            return contents;
        }
        List<IObject> sortedContents = new ArrayList<>(contents);
        sortedContents.sort((o1, o2) -> {
            BoundingBox b1 = o1.getBoundingBox();
            BoundingBox b2 = o2.getBoundingBox();
            if (b1 == null && b2 == null) {
                return 0;
            }
            if (b1 == null) {
                return 1;
            }
            if (b2 == null) {
                return -1;
            }

            int cmp;
            cmp = Integer.compare(b1.getPageNumber(), b2.getPageNumber());
            if (cmp != 0) {
                return cmp;
            }
            cmp = Integer.compare(b1.getLastPageNumber(), b2.getLastPageNumber());
            if (cmp != 0) {
                return cmp;
            }

            cmp = Double.compare(b2.getTopY(), b1.getTopY());
            if (cmp != 0) {
                return cmp;
            }
            cmp = Double.compare(b1.getLeftX(), b2.getLeftX());
            if (cmp != 0) {
                return cmp;
            }
            cmp = Double.compare(b1.getBottomY(), b2.getBottomY());
            if (cmp != 0) {
                return cmp;
            }
            cmp = Double.compare(b1.getRightX(), b2.getRightX());
            {
                return cmp;
            }
        });
        return sortedContents;
    }

    /**
     * Sorts document contents according to the configured reading order.
     *
     * @param contents the document contents organized by page
     * @param config the configuration containing reading order settings
     */
    public static void sortContents(List<List<IObject>> contents, Config config) {
        String readingOrder = config.getReadingOrder();

        // xycut: XY-Cut++ sorting (per-page, stateless — safe to parallelize)
        if (Config.READING_ORDER_XYCUT.equals(readingOrder)) {
            int totalPages = StaticContainers.getDocument().getNumberOfPages();
            IntStream pages = IntStream.range(0, totalPages);
            if (config.getThreads() > 1) {
                pages.parallel().forEach(pageNumber ->
                    contents.set(pageNumber, XYCutPlusPlusSorter.sort(contents.get(pageNumber))));
            } else {
                pages.forEach(pageNumber ->
                    contents.set(pageNumber, XYCutPlusPlusSorter.sort(contents.get(pageNumber))));
            }
            return;
        }

        // Log warning for unknown reading order values
        if (!Config.READING_ORDER_OFF.equals(readingOrder)) {
            LOGGER.log(Level.WARNING, "Unknown reading order value ''{0}'', using default ''off''", readingOrder);
        }

        // off: skip sorting (keep PDF COS object order)
    }
}
