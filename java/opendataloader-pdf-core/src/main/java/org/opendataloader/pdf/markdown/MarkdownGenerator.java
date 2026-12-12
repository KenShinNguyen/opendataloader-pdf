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
package org.opendataloader.pdf.markdown;

import org.opendataloader.pdf.api.Config;
import org.opendataloader.pdf.containers.StaticLayoutContainers;
import org.opendataloader.pdf.entities.SemanticFormula;
import org.opendataloader.pdf.entities.EnrichedImageChunk;
import org.opendataloader.pdf.entities.MarginAnnotation;
import org.opendataloader.pdf.entities.SemanticPicture;
import org.opendataloader.pdf.utils.Base64ImageUtils;
import org.opendataloader.pdf.utils.GeneratorUtils;
import org.opendataloader.pdf.utils.ImagesUtils;
import org.opendataloader.pdf.utils.OutputType;
import org.opendataloader.pdf.utils.TableOrientation;
import org.verapdf.wcag.algorithms.entities.*;
import org.verapdf.wcag.algorithms.entities.content.*;
import org.verapdf.wcag.algorithms.entities.lists.ListItem;
import org.verapdf.wcag.algorithms.entities.lists.PDFList;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderCell;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderRow;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.listLabelsDetection.NumberingStyleNames;

import java.io.Closeable;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MarkdownGenerator implements Closeable {

    protected static final Logger LOGGER = Logger.getLogger(MarkdownGenerator.class.getCanonicalName());
    protected final java.io.Writer markdownWriter;
    protected final String markdownFileName;
    protected int tableNesting = 0;
    protected boolean isImageSupported;
    protected String markdownPageSeparator;
    /**
     * Page numbers (1-based) selected by --pages; an empty set means all pages.
     * Sourced from the raw {@link Config#getPageNumbers()} list (not the
     * validated set built by {@code DocumentProcessor.getValidPageNumbers}).
     * Safe to compare against {@code pageNumber + 1} because the surrounding
     * loop is bounded by the document's actual page count, so out-of-range
     * values from the raw list are never tested for membership.
     */
    protected final Set<Integer> selectedPageNumbers;
    protected boolean embedImages = false;
    protected String imageFormat = Config.IMAGE_FORMAT_PNG;
    protected boolean includeHeaderFooter = false;
    /**
     * Indent carried by the list currently being written, so a list nested under a list
     * item lines up under that item's text. Empty at the top level.
     */
    protected String listIndent = "";
    protected static final String strikethroughTextMD = "~~";
    /**
     * A '<' only opens a tag when a name-like character follows it, so that is
     * the only case worth escaping.
     */
    private static final Pattern TAG_OPENING = Pattern.compile("<(?=[A-Za-z!/?])");
    /**
     * Longest run of digits still reused as a Markdown ordered-list marker. A longer
     * "number" is not numbering, and CommonMark caps ordered-list markers at 9 digits.
     */
    private static final int MAX_LIST_NUMBER_DIGITS = 9;
    /**
     * English ordinal suffixes - see {@link #continuesAsOrdinalSuffix}. Lowercased before
     * the lookup, so this set only needs the lowercase forms.
     */
    private static final Set<String> ORDINAL_SUFFIXES = Set.of("st", "nd", "rd", "th");

    MarkdownGenerator(File inputPdf, Config config) throws IOException {
        String cutPdfFileName = inputPdf.getName();
        this.markdownFileName = config.getOutputFolder() + File.separator + cutPdfFileName.substring(0, cutPdfFileName.length() - 3) + "md";
        this.markdownWriter = new FileWriter(markdownFileName, StandardCharsets.UTF_8);
        this.isImageSupported = !config.isImageOutputOff() && config.isGenerateMarkdown();
        this.markdownPageSeparator = config.getMarkdownPageSeparator();
        this.selectedPageNumbers = new HashSet<>(config.getPageNumbers());
        this.embedImages = config.isEmbedImages();
        this.imageFormat = config.getImageFormat();
        this.includeHeaderFooter = config.isIncludeHeaderFooter();
    }

    /**
     * Creates a MarkdownGenerator that writes to an arbitrary Writer (e.g., stdout).
     */
    public MarkdownGenerator(java.io.Writer writer, Config config) {
        this.markdownFileName = null;
        this.markdownWriter = writer;
        this.isImageSupported = false;
        this.markdownPageSeparator = config.getMarkdownPageSeparator();
        this.selectedPageNumbers = new HashSet<>(config.getPageNumbers());
        this.embedImages = false;
        this.imageFormat = config.getImageFormat();
        this.includeHeaderFooter = config.isIncludeHeaderFooter();
    }

    public void writeToMarkdown(List<List<IObject>> contents) {
        try {
            boolean joinAcrossBreaks = markdownPageSeparator.isEmpty();
            List<IObject> flat = new ArrayList<>();
            for (int pageNumber = 0; pageNumber < StaticContainers.getDocument().getNumberOfPages(); pageNumber++) {
                for (IObject content : contents.get(pageNumber)) {
                    if (isSupportedContent(content) || content instanceof SemanticHeaderOrFooter) {
                        flat.add(content);
                    }
                }
            }
            bodyFontSize = computeBodyFontSize(flat);
            Set<IObject> consumed = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            int flatIndex = 0;
            for (int pageNumber = 0; pageNumber < StaticContainers.getDocument().getNumberOfPages(); pageNumber++) {
                if (selectedPageNumbers.isEmpty() || selectedPageNumbers.contains(pageNumber + 1)) {
                    writePageSeparator(pageNumber);
                }
                for (IObject content : contents.get(pageNumber)) {
                    boolean inFlat = isSupportedContent(content) || content instanceof SemanticHeaderOrFooter;
                    int index = inFlat ? flatIndex++ : -1;
                    if (!isSupportedContent(content) || consumed.contains(content)) {
                        continue;
                    }
                    if (joinAcrossBreaks && isPlainParagraph(content)) {
                        String joined = joinBrokenParagraph(flat, index, consumed);
                        if (joined != null) {
                            markdownWriter.write(getCorrectMarkdownString(joined));
                            writeContentsSeparator();
                            continue;
                        }
                    }
                    if (content instanceof TableBorder && ((TableBorder) content).getNextTable() != null
                            && !((TableBorder) content).isTextBlock()) {
                        markContinuationsConsumed(flat, index, consumed);
                    }
                    this.write(content);
                    writeContentsSeparator();
                }
            }

            LOGGER.log(Level.INFO, "Created {0}", markdownFileName);
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Unable to create markdown output: " + e.getMessage());
        }
    }

    private int footnoteReferenceSection = 1;
    private int lastFootnoteReference = 0;
    private int footnoteDefinitionSection = 1;
    private int lastFootnoteDefinition = 0;
    private double bodyFontSize = 0;
    private static final Pattern FOOTNOTE_PLACEHOLDER = Pattern.compile("\u0001(\\d{1,3})\u0002");
    private static final Pattern NOTE_PARAGRAPH = Pattern.compile("^(\\d{1,3})\\.?\\s+(?=\\S)");
    private static final double MAX_FOOTNOTE_TEXT_SIZE_RATIO = 0.92;

    /**
     * Note numbers restart in every chapter, and a Markdown footnote label must be unique
     * in the file, so the n-th run of notes is labelled "n-k" from the second run on; a run
     * ends when a number does not exceed the one before it. References and definitions are
     * counted separately and restart together, chapter by chapter.
     */
    private String resolveFootnoteMarkers(String text) {
        if (text.indexOf(FOOTNOTE_MARKER_START) < 0) {
            return text;
        }
        Matcher matcher = FOOTNOTE_PLACEHOLDER.matcher(text);
        StringBuilder result = new StringBuilder(text.length() + 8);
        int copied = 0;
        while (matcher.find()) {
            int number = Integer.parseInt(matcher.group(1));
            if (number <= lastFootnoteReference) {
                footnoteReferenceSection++;
            }
            lastFootnoteReference = number;
            result.append(text, copied, matcher.start())
                    .append("[^").append(footnoteLabel(footnoteReferenceSection, number)).append(']');
            copied = matcher.end();
        }
        result.append(text, copied, text.length());
        return result.toString().replace(String.valueOf(FOOTNOTE_MARKER_START), "")
                .replace(String.valueOf(FOOTNOTE_MARKER_END), "");
    }

    private static String footnoteLabel(int section, int number) {
        return section == 1 ? String.valueOf(number) : section + "-" + number;
    }

    private String footnoteDefinitionLabel(int number) {
        if (number <= lastFootnoteDefinition) {
            footnoteDefinitionSection++;
        }
        lastFootnoteDefinition = number;
        return footnoteLabel(footnoteDefinitionSection, number);
    }

    /** Body font size: the paragraph size covering the most characters. */
    private static double computeBodyFontSize(List<IObject> flat) {
        java.util.Map<Double, Integer> sizes = new java.util.HashMap<>();
        for (IObject object : flat) {
            if (isPlainParagraph(object)) {
                SemanticTextNode node = (SemanticTextNode) object;
                String value = node.getValue();
                sizes.merge(Math.round(node.getFontSize() * 2) / 2.0, value == null ? 0 : value.length(), Integer::sum);
            }
        }
        return sizes.entrySet().stream().max(java.util.Map.Entry.comparingByValue())
                .map(java.util.Map.Entry::getKey).orElse(0.0);
    }

    private boolean isFootnoteSized(double fontSize) {
        return bodyFontSize > 0 && fontSize > 0 && fontSize < bodyFontSize * MAX_FOOTNOTE_TEXT_SIZE_RATIO;
    }

    /** A block of notes at the foot of a page: every item numbered and set below body size. */
    private boolean isFootnoteList(PDFList list) {
        if (isInsideTable() || list.getNumberOfListItems() == 0) {
            return false;
        }
        for (ListItem item : list.getListItems()) {
            if (item.getLinesNumber() == 0 || !isFootnoteSized(item.getLines().get(0).getFontSize())
                    || !NOTE_PARAGRAPH.matcher(item.getLines().get(0).getValue().trim()).find()) {
                return false;
            }
        }
        return true;
    }

    private void writeFootnoteList(PDFList list) throws IOException {
        for (ListItem item : list.getListItems()) {
            writeFootnoteDefinition(GeneratorUtils.getTextFromLines(item.getLines(), OutputType.MD));
        }
    }

    /** Writes "[^label]: text" for a note whose text still starts with its number. */
    private boolean writeFootnoteDefinition(String noteText) throws IOException {
        String trimmed = noteText.trim();
        Matcher number = NOTE_PARAGRAPH.matcher(trimmed);
        if (!number.find()) {
            return false;
        }
        String label = footnoteDefinitionLabel(Integer.parseInt(number.group(1)));
        String body = trimmed.substring(number.end()).replace(MarkdownSyntax.LINE_BREAK, MarkdownSyntax.SPACE);
        markdownWriter.write("[^" + label + "]: ");
        markdownWriter.write(getCorrectMarkdownString(body));
        writeLineBreak();
        return true;
    }

    /**
     * The later parts of a table that runs over page breaks are written with its first
     * part (see {@link #writeTable}); here they and the "(Continued)" captions between
     * them are taken out of the normal flow.
     */
    private void markContinuationsConsumed(List<IObject> flat, int index, Set<IObject> consumed) {
        TableBorder next = ((TableBorder) flat.get(index)).getNextTable();
        for (int i = index + 1; i < flat.size() && next != null; i++) {
            IObject object = flat.get(i);
            if (object == next) {
                consumed.add(object);
                next = next.getNextTable();
            } else if (org.opendataloader.pdf.processors.TableBorderProcessor.isContinuationCaption(object)) {
                consumed.add(object);
            }
        }
    }

    /** Elements that may sit between the two halves of a paragraph cut by a page or figure. */
    private static final int MAX_INTERRUPTIONS = 8;
    private static final Pattern CAPTION_START = Pattern.compile("(?i)^(figure|fig\\.|table|box|exhibit|chart)\\s+\\d");
    private static final Pattern NUMBERED_NOTE = Pattern.compile("^\\d{1,3}\\.?\\s");

    /**
     * A paragraph that a page break, a figure or a block of footnotes cuts in two comes
     * out of the layout as two paragraphs, the second starting mid-sentence in lower case,
     * with the footnotes or the figure in between ("...subjective, and" / footnotes /
     * "fatalistic in their perspective."). This writes the two halves (and any further
     * continuation) as one paragraph; the interrupting elements are written after it, in
     * their original order. Returns null when {@code flat.get(index)} is not cut.
     */
    private String joinBrokenParagraph(List<IObject> flat, int index, Set<IObject> consumed) {
        IObject current = flat.get(index);
        String text = paragraphText((SemanticTextNode) current);
        boolean joinedAny = false;
        int position = index;
        while (endsMidSentence(text)) {
            int next = findContinuation(flat, position, (SemanticTextNode) current);
            if (next < 0) {
                break;
            }
            IObject continuation = flat.get(next);
            text = joinHalves(text, continuationText(continuation));
            consumed.add(continuation);
            joinedAny = true;
            position = next;
            if (!isPlainParagraph(continuation)) {
                break;
            }
            current = continuation;
        }
        return joinedAny ? text : null;
    }

    private int findContinuation(List<IObject> flat, int index, SemanticTextNode paragraph) {
        int skipped = 0;
        for (int i = index + 1; i < flat.size() && skipped <= MAX_INTERRUPTIONS; i++) {
            IObject candidate = flat.get(i);
            String continuation = continuationText(candidate);
            if (continuation != null) {
                return startsLowerCase(continuation) ? i : -1;
            }
            if (!isInterruption(candidate, paragraph)) {
                return -1;
            }
            skipped++;
        }
        return -1;
    }

    /** Text of a paragraph, or of a one-item list made from a continuation line, else null. */
    private String continuationText(IObject object) {
        if (isPlainParagraph(object)) {
            return paragraphText((SemanticTextNode) object);
        }
        if (object instanceof PDFList && ((PDFList) object).getNumberOfListItems() == 1) {
            ListItem item = ((PDFList) object).getListItems().get(0);
            StringBuilder builder = new StringBuilder();
            for (TextLine line : item.getLines()) {
                if (builder.length() > 0) {
                    builder.append(' ');
                }
                getTextFromLineForMarkdown(line, builder);
            }
            String value = builder.toString().trim();
            return startsLowerCase(value) ? value : null;
        }
        return null;
    }

    private boolean isInterruption(IObject object, SemanticTextNode paragraph) {
        if (object instanceof SemanticHeaderOrFooter || object instanceof ImageChunk
                || object instanceof SemanticPicture) {
            return true;
        }
        if (object instanceof SemanticHeading || object instanceof TableBorder) {
            return false;
        }
        double bodySize = paragraph.getFontSize();
        if (object instanceof PDFList) {
            PDFList list = (PDFList) object;
            for (ListItem item : list.getListItems()) {
                if (item.getLinesNumber() == 0 || item.getLines().get(0).getFontSize() >= bodySize * 0.95
                        || !NUMBERED_NOTE.matcher(item.getLines().get(0).getValue().trim()).find()) {
                    return false;
                }
            }
            return true;
        }
        if (object instanceof SemanticTextNode) {
            SemanticTextNode node = (SemanticTextNode) object;
            String value = node.getValue() == null ? "" : node.getValue().trim();
            if (object instanceof SemanticCaption || CAPTION_START.matcher(value).find()) {
                return true;
            }
            return node.getFontSize() < bodySize * 0.95 && NUMBERED_NOTE.matcher(value).find();
        }
        return false;
    }

    private static boolean isPlainParagraph(IObject object) {
        return object != null && object.getClass() == SemanticParagraph.class;
    }

    private String paragraphText(SemanticTextNode node) {
        return GeneratorUtils.getTextFromTextNode(node, OutputType.MD);
    }

    private static boolean endsMidSentence(String text) {
        String trimmed = text == null ? "" : text.stripTrailing();
        if (trimmed.isEmpty()) {
            return false;
        }
        char last = trimmed.charAt(trimmed.length() - 1);
        return Character.isLowerCase(last) || last == ',' || last == ';' || last == '-' || last == '–';
    }

    private static boolean startsLowerCase(String text) {
        return text != null && !text.isEmpty() && Character.isLowerCase(text.charAt(0));
    }

    private static String joinHalves(String first, String second) {
        String head = first.stripTrailing();
        if (head.endsWith("-") && head.length() > 1 && Character.isLetter(head.charAt(head.length() - 2))) {
            int start = head.length() - 1;
            while (start > 0 && Character.isLetter(head.charAt(start - 1))) {
                start--;
            }
            String before = head.substring(start, head.length() - 1);
            int end = 0;
            while (end < second.length() && Character.isLetter(second.charAt(end))) {
                end++;
            }
            if (GeneratorUtils.isEnglishWord(before + second.substring(0, end))) {
                return head.substring(0, head.length() - 1) + second;
            }
            return head + second;
        }
        return head + " " + second;
    }

    protected void writePageSeparator(int pageNumber) throws IOException {
        if (!markdownPageSeparator.isEmpty()) {
            markdownWriter.write(markdownPageSeparator.contains(Config.PAGE_NUMBER_STRING)
                ? markdownPageSeparator.replace(Config.PAGE_NUMBER_STRING, String.valueOf(pageNumber + 1))
                : markdownPageSeparator);
            writeContentsSeparator();
        }
    }

    protected boolean isSupportedContent(IObject content) {
        if (content instanceof SemanticHeaderOrFooter) {
            return includeHeaderFooter;
        }
        return content instanceof SemanticTextNode || // Heading, Paragraph etc...
            content instanceof SemanticFormula ||
            content instanceof SemanticPicture ||
            content instanceof TableBorder ||
            content instanceof PDFList ||
            content instanceof SemanticTOC ||
            (content instanceof ImageChunk && isImageSupported);
    }

    protected void writeContentsSeparator() throws IOException {
        writeLineBreak();
        writeLineBreak();
    }

    protected void write(IObject object) throws IOException {
        if (object instanceof SemanticHeaderOrFooter) {
            writeHeaderOrFooter((SemanticHeaderOrFooter) object);
        } else if (object instanceof SemanticPicture) {
            writePicture((SemanticPicture) object);
        } else if (object instanceof ImageChunk) {
            writeImage((ImageChunk) object);
        } else if (object instanceof SemanticFormula) {
            writeFormula((SemanticFormula) object);
        } else if (object instanceof SemanticHeading) {
            writeHeading((SemanticHeading) object);
        } else if (object instanceof MarginAnnotation) {
            writeAnnotation((MarginAnnotation) object);
        } else if (object instanceof SemanticParagraph) {
            writeParagraph((SemanticParagraph) object);
        } else if (object instanceof SemanticTextNode) {
            writeSemanticTextNode((SemanticTextNode) object);
        } else if (object instanceof TableBorder) {
            writeTableOrTextBlock((TableBorder) object);
        } else if (object instanceof PDFList) {
            writeList((PDFList) object);
        } else if (object instanceof SemanticTOC) {
            writeTOC((SemanticTOC) object);
        }
    }

    /**
     * Wraps an image relative path as a CommonMark angle-bracket link destination
     * (`<...>`). The bare form `(my paper.png)` is terminated by the first space or
     * unbalanced parenthesis, so paths inheriting filenames with spaces, parens, or
     * brackets break in renderers (#405). The angle-bracket form is the
     * spec-recommended way to embed such paths and lets the on-disk path stay
     * byte-identical to the rendered link, which preserves user intent for both the
     * default `<stem>_images/` directory and any `--image-dir` value.
     *
     * Only `<`, `>`, and `\` are reserved inside the angle-bracket form; escape
     * those with a backslash. Newlines have no representable form in a link
     * destination — replace them with spaces so the destination stays well-formed.
     */
    static String formatMarkdownLinkDestination(String path) {
        if (path == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder(path.length() + 2);
        sb.append('<');
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c == '<' || c == '>' || c == '\\') {
                sb.append('\\').append(c);
            } else if (c == '\n' || c == '\r') {
                sb.append(' ');
            } else {
                sb.append(c);
            }
        }
        sb.append('>');
        return sb.toString();
    }

    protected void writeImage(ImageChunk image) {
        try {
            String absolutePath = String.format(MarkdownSyntax.IMAGE_FILE_NAME_FORMAT, StaticLayoutContainers.getImagesDirectory(), File.separator, image.getIndex(), imageFormat);
            String relativePath = String.format(MarkdownSyntax.IMAGE_FILE_NAME_FORMAT, StaticLayoutContainers.getImagesDirectoryName(), "/", image.getIndex(), imageFormat);

            if (ImagesUtils.isImageFileExists(absolutePath)) {
                String imageSource;
                if (embedImages) {
                    File imageFile = new File(absolutePath);
                    imageSource = Base64ImageUtils.toDataUri(imageFile, imageFormat);
                    if (imageSource == null) {
                        LOGGER.log(Level.WARNING, "Failed to convert image to Base64: {0}", absolutePath);
                    }
                } else {
                    imageSource = formatMarkdownLinkDestination(relativePath);
                }
                if (imageSource != null) {
                    // No "image N" fallback: PDF/UA forbids false alternatives,
                    // and an empty Markdown alt lets screen readers skip the
                    // image as a decorative element rather than reading a
                    // meaningless synthetic label.
                    String altText = (image instanceof EnrichedImageChunk && ((EnrichedImageChunk) image).hasDescription())
                            ? ((EnrichedImageChunk) image).sanitizeDescription()
                            : "";
                    String imageString = String.format(MarkdownSyntax.IMAGE_FORMAT, getCorrectMarkdownString(altText), imageSource);
                    markdownWriter.write(imageString);
                }
            }
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Unable to write image for markdown output: " + e.getMessage());
        }
    }

    /**
     * Writes a SemanticPicture with its description as alt text.
     *
     * @param picture The picture to write
     */
    protected void writePicture(SemanticPicture picture) {
        try {
            String absolutePath = String.format(MarkdownSyntax.IMAGE_FILE_NAME_FORMAT, StaticLayoutContainers.getImagesDirectory(), File.separator, picture.getPictureIndex(), imageFormat);
            String relativePath = String.format(MarkdownSyntax.IMAGE_FILE_NAME_FORMAT, StaticLayoutContainers.getImagesDirectoryName(), "/", picture.getPictureIndex(), imageFormat);

            if (ImagesUtils.isImageFileExists(absolutePath)) {
                String imageSource;
                if (embedImages) {
                    File imageFile = new File(absolutePath);
                    imageSource = Base64ImageUtils.toDataUri(imageFile, imageFormat);
                    if (imageSource == null) {
                        LOGGER.log(Level.WARNING, "Failed to convert image to Base64: {0}", absolutePath);
                    }
                } else {
                    imageSource = formatMarkdownLinkDestination(relativePath);
                }
                if (imageSource != null) {
                    String altText = picture.hasDescription()
                            ? picture.sanitizeDescription()
                            : "";
                    String imageString = String.format(MarkdownSyntax.IMAGE_FORMAT, getCorrectMarkdownString(altText), imageSource);
                    markdownWriter.write(imageString);
                }
            }
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Unable to write picture for markdown output: " + e.getMessage());
        }
    }

    /**
     * Writes a formula in LaTeX format wrapped in $$ delimiters.
     *
     * @param formula The formula to write
     */
    protected void writeFormula(SemanticFormula formula) throws IOException {
        markdownWriter.write(MarkdownSyntax.MATH_BLOCK_START);
        markdownWriter.write(MarkdownSyntax.LINE_BREAK);
        markdownWriter.write(formula.getLatex());
        markdownWriter.write(MarkdownSyntax.LINE_BREAK);
        markdownWriter.write(MarkdownSyntax.MATH_BLOCK_END);
    }

    protected void writeHeaderOrFooter(SemanticHeaderOrFooter headerOrFooter) throws IOException {
        for (IObject content : headerOrFooter.getContents()) {
            if (isSupportedContent(content)) {
                write(content);
                writeContentsSeparator();
            }
        }
    }

    protected void writeList(PDFList list) throws IOException {
        if (isFootnoteList(list)) {
            writeFootnoteList(list);
            return;
        }
        String parentIndent = listIndent;
        for (ListItem item : list.getListItems()) {
            String itemText = GeneratorUtils.getTextFromLines(item.getLines(), OutputType.MD);
            String marker = "";
            if (!isInsideTable()) {
                marker = listItemMarker(list.getNumberingStyle(), itemText, item.getLabelLength());
                if (markerReplacesLabel(list.getNumberingStyle(), marker)) {
                    itemText = stripListLabel(itemText, item.getLabelLength());
                }
                markdownWriter.write(parentIndent);
                markdownWriter.write(marker);
            }
            markdownWriter.write(getCorrectMarkdownString(itemText));
            writeLineBreak();

            List<IObject> itemContents = item.getContents();
            if (!itemContents.isEmpty()) {
                writeLineBreak();
                // Content of a nested list has to start at or past the column where this
                // item's own text starts, or Markdown reads it as a sibling of this item
                // instead of a child of it.
                listIndent = parentIndent + repeatSpace(marker.length());
                writeContents(itemContents, false);
                listIndent = parentIndent;
            }
        }
        listIndent = parentIndent;
    }

    /**
     * The Markdown marker to open a list item with.
     *
     * <p>Every list used to open with "-", which left an ordered list carrying two
     * markers: the bullet, and the label still sitting in the item's own text
     * ("- 1. Desire to belong"). Markdown can express decimal numbering natively, so a
     * decimal list reuses the document's own label as the marker - which also keeps the
     * numbering of a list split across a page break running on from where it left off,
     * rather than restarting at 1.
     *
     * <p>Roman numerals and letters have no Markdown equivalent. Rendering them as
     * decimals would renumber the document, so those keep the bullet and leave the label
     * in the text where it can still be read.
     */
    static String listItemMarker(String numberingStyle, String itemText, int labelLength) {
        String bullet = MarkdownSyntax.LIST_ITEM + MarkdownSyntax.SPACE;
        if (!NumberingStyleNames.ARABIC_NUMBERS.equals(numberingStyle)) {
            return bullet;
        }
        String label = readLabel(itemText, labelLength);
        if (label == null) {
            return bullet;
        }
        char last = label.charAt(label.length() - 1);
        if (last != '.' && last != ')') {
            label = label + '.';
        }
        return label + MarkdownSyntax.SPACE;
    }

    /**
     * Whether the marker already stands in for the item's label, so the label has to
     * come off the item's text: a bullet replaces it, and a reused decimal label would
     * otherwise be written twice.
     */
    static boolean markerReplacesLabel(String numberingStyle, String marker) {
        return NumberingStyleNames.UNORDERED.equals(numberingStyle)
            || !marker.startsWith(MarkdownSyntax.LIST_ITEM);
    }

    /**
     * The item's numbering label, or null when it is absent, is not a plain number
     * followed by at most one delimiter, or is really the front of a longer numeral.
     *
     * <p>List detection runs on geometry, not meaning, and a paragraph that happens to
     * open with a decimal number reads the same way a genuine one-item list does: text
     * starting with digits, optionally a delimiter. "0.24% of all crypto transactions..."
     * was detected this way - correct as a text span, but the reported label is the start
     * of "0.24", not a list marker. Reusing it verbatim split the number itself: the label
     * became the marker and the rest of "0.24%" was left dangling as the item's text
     * ("0. .24% of all crypto..." when the reported span was just "0"; "0..24%..." if it
     * had swallowed the dot too).
     *
     * <p>The two-digit-count check below - looking at where itemText's leading digit run
     * actually ends, not just at the reported labelLength - catches both spans: whichever
     * one the geometry layer reports, "0" or "0.", the character(s) right after that
     * digit run are a delimiter immediately followed by another digit, and no genuine
     * numbering scheme continues a label straight into a decimal fraction that way -
     * "1. Desire to belong" is followed by a space, not "1.5". That's enough to tell the
     * two apart without needing to know anything else about the document.
     *
     * <p>An ordinal number in running prose reads the same way for the same reason: "1st
     * point of refutation..." starts with digits, so it was detected as a one-item list
     * with a reported label of "1" - a real span of the text, but the start of "1st", not
     * a list marker. Reusing it split the word itself: the label became the marker and
     * "st point of refutation..." was left as the item's text ("1. st point of
     * refutation..."). {@link #continuesAsOrdinalSuffix}, checked from the same leading
     * digit run, catches this the same way {@link #continuesAsDecimalFraction} catches a
     * decimal: no genuine numbering label runs straight into "st"/"nd"/"rd"/"th" either.
     */
    private static String readLabel(String itemText, int labelLength) {
        if (labelLength <= 0 || labelLength > itemText.length()) {
            return null;
        }
        String label = itemText.substring(0, labelLength).trim();
        if (label.isEmpty()) {
            return null;
        }
        int digits = 0;
        while (digits < label.length() && Character.isDigit(label.charAt(digits))) {
            digits++;
        }
        if (digits == 0 || digits > MAX_LIST_NUMBER_DIGITS || label.length() > digits + 1) {
            return null;
        }
        if (label.length() == digits + 1) {
            char delimiter = label.charAt(digits);
            if (delimiter != '.' && delimiter != ')') {
                return null;
            }
        }
        if (labelLength < itemText.length() && Character.isDigit(itemText.charAt(labelLength))) {
            return null;
        }
        if (continuesAsDecimalFraction(itemText, digits) || continuesAsOrdinalSuffix(itemText, digits)) {
            return null;
        }
        return label;
    }

    /**
     * Whether itemText, read from the end of its own leading digit run (not just up to
     * whatever labelLength the geometry layer reported), continues straight into a
     * decimal fraction: a '.' or ',' immediately followed by another digit. The geometry
     * layer can report either "0" or "0." as the label for "0.24%..." - the digit run
     * itself is the same either way, so checking from there catches the fraction
     * regardless of exactly where the reported span stopped, including the "0" case the
     * digit-immediately-after check above doesn't reach (the character right after "0" is
     * the delimiter, not a digit).
     */
    private static boolean continuesAsDecimalFraction(String itemText, int leadingDigits) {
        if (leadingDigits >= itemText.length()) {
            return false;
        }
        char afterDigits = itemText.charAt(leadingDigits);
        if (afterDigits != '.' && afterDigits != ',') {
            return false;
        }
        int afterDelimiter = leadingDigits + 1;
        return afterDelimiter < itemText.length() && Character.isDigit(itemText.charAt(afterDelimiter));
    }

    /**
     * Whether itemText, read from the end of its own leading digit run, continues straight
     * into an English ordinal suffix ("st", "nd", "rd", "th") that is not itself the start
     * of some longer word ("1sting" is not "1st" + "ing" read as prose) - the same
     * end-of-digit-run check {@link #continuesAsDecimalFraction} uses for a decimal
     * fraction, for the same reason: no genuine numbering label is followed immediately by
     * an ordinal suffix, so finding one here means the digits are the front of an ordinal
     * number in running text, not a label.
     */
    private static boolean continuesAsOrdinalSuffix(String itemText, int leadingDigits) {
        int suffixEnd = leadingDigits + 2;
        if (suffixEnd > itemText.length()) {
            return false;
        }
        String suffix = itemText.substring(leadingDigits, suffixEnd).toLowerCase(Locale.ROOT);
        if (!ORDINAL_SUFFIXES.contains(suffix)) {
            return false;
        }
        return suffixEnd == itemText.length() || !Character.isLetter(itemText.charAt(suffixEnd));
    }

    /**
     * Drops the item's numbering label from its text.
     *
     * <p>Called only when the marker already stands in for the label: a bullet, which
     * replaces it, or a reused decimal label, which would otherwise be written twice.
     * A roman or lettered label is left in the text, because nothing in the marker
     * carries it.
     */
    static String stripListLabel(String itemText, int labelLength) {
        if (labelLength <= 0 || labelLength > itemText.length()) {
            return itemText;
        }
        int start = labelLength;
        while (start < itemText.length() && itemText.charAt(start) == ' ') {
            start++;
        }
        return itemText.substring(start);
    }

    private static String repeatSpace(int length) {
        StringBuilder spaces = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            spaces.append(' ');
        }
        return spaces.toString();
    }

    protected void writeTOC(SemanticTOC toc) throws IOException {
        for (IObject item : toc.getTOCItems()) {
            if (item instanceof SemanticTOC) {
                writeTOC((SemanticTOC)item);
            } else if (item instanceof SemanticTOCI) {
                SemanticTOCI tocItem = (SemanticTOCI)item;
                markdownWriter.write(getCorrectMarkdownString(GeneratorUtils.getTextFromLines(tocItem.getLines(), OutputType.MD)));
                writeLineBreak();

                List<IObject> itemContents = tocItem.getContents();
                if (!itemContents.isEmpty()) {
                    writeLineBreak();
                    writeContents(itemContents, false);
                }
                writeLineBreak();
            }
        }
    }

    protected void writeSemanticTextNode(SemanticTextNode textNode) throws IOException {
        String value = GeneratorUtils.getTextFromTextNode(textNode, OutputType.MD);
        if (StaticContainers.isKeepLineBreaks()) {
            if (textNode instanceof SemanticHeading) {
                value = value.replace(MarkdownSyntax.LINE_BREAK, MarkdownSyntax.SPACE);
            } else if (isInsideTable()) {
                value = value.replace(MarkdownSyntax.LINE_BREAK, getLineBreak());
            }
        } else if (isInsideTable()) {
            // Always replace line breaks with space in table cells for proper markdown table formatting
            value = value.replace(MarkdownSyntax.LINE_BREAK, MarkdownSyntax.SPACE);
        }

        markdownWriter.write(getCorrectMarkdownString(value));
    }



    /**
     * A {@link TableBorder} the geometry layer flags {@link TableBorder#isTextBlock()} is
     * a single boxed passage with a border around it, not tabular data - a highlighted
     * excerpt or a callout, geometrically bounded the same way a table cell is, but with
     * nothing to align into columns. {@code TableSerializer} already demotes exactly this
     * case to a plain JSON {@code "text block"} rather than a one-cell {@code "table"} with
     * {@code rows}/{@code cells}; Markdown didn't make the same distinction, so a boxed
     * paragraph came out as a spurious `\|...\|` / `\|---\|` table instead of running prose -
     * `writeTable` unconditionally for every {@link TableBorder}. Rendering the box's own
     * contents the ordinary way here, the same contents {@code TableSerializer} reads from
     * {@code getCell(0, 0)}, keeps Markdown's table boundary consistent with JSON's: both
     * agree on which {@link TableBorder}s are real tables and which aren't, since both read
     * the same {@code isTextBlock()} flag rather than each drawing its own line.
     */
    protected void writeTableOrTextBlock(TableBorder table) throws IOException {
        if (table.isTextBlock()) {
            writeContents(table.getCell(0, 0).getContents(), false);
        } else {
            writeTable(table);
        }
    }

    protected void writeTable(TableBorder table) throws IOException {
        enterTable();
        int orientation = TableOrientation.of(table);
        int rows = TableOrientation.readRows(orientation, table);
        int columns = TableOrientation.readColumns(orientation, table);
        for (int rowNumber = 0; rowNumber < rows; rowNumber++) {
            markdownWriter.write(MarkdownSyntax.TABLE_COLUMN_SEPARATOR);
            for (int colNumber = 0; colNumber < columns; colNumber++) {
                int pageRow = TableOrientation.pageRow(orientation, table, rowNumber, colNumber);
                int pageColumn = TableOrientation.pageColumn(orientation, table, rowNumber, colNumber);
                TableBorderCell cell = table.getRow(pageRow).getCell(pageColumn);
                if (cell.getRowNumber() == pageRow && cell.getColNumber() == pageColumn) {
                    List<IObject> cellContents = cell.getContents();
                    writeContents(cellContents, true);
                } else {
                    writeSpace();
                }
                markdownWriter.write(MarkdownSyntax.TABLE_COLUMN_SEPARATOR);
            }
            markdownWriter.write(MarkdownSyntax.LINE_BREAK);
            //Due to markdown syntax we have to separate column headers
            if (rowNumber == 0) {
                markdownWriter.write(MarkdownSyntax.TABLE_COLUMN_SEPARATOR);
                for (int i = 0; i < columns; i++) {
                    markdownWriter.write(MarkdownSyntax.TABLE_HEADER_SEPARATOR);
                    markdownWriter.write(MarkdownSyntax.TABLE_COLUMN_SEPARATOR);
                }
                markdownWriter.write(MarkdownSyntax.LINE_BREAK);
            }
        }
        if (orientation == TableOrientation.UPRIGHT && !table.isTextBlock()) {
            String header = rowText(table, 0);
            for (TableBorder next = table.getNextTable(); next != null; next = next.getNextTable()) {
                for (int rowNumber = 0; rowNumber < next.getNumberOfRows(); rowNumber++) {
                    if (rowNumber == 0 && rowText(next, 0).equals(header)) {
                        continue;
                    }
                    writePageRow(next, rowNumber);
                }
            }
        }
        leaveTable();
    }

    /** One row of a continuation part, written as a row of the table it continues. */
    private void writePageRow(TableBorder table, int rowNumber) throws IOException {
        TableBorderRow row = table.getRow(rowNumber);
        markdownWriter.write(MarkdownSyntax.TABLE_COLUMN_SEPARATOR);
        for (int colNumber = 0; colNumber < table.getNumberOfColumns(); colNumber++) {
            TableBorderCell cell = row.getCell(colNumber);
            if (cell.getRowNumber() == rowNumber && cell.getColNumber() == colNumber) {
                writeContents(cell.getContents(), true);
            } else {
                writeSpace();
            }
            markdownWriter.write(MarkdownSyntax.TABLE_COLUMN_SEPARATOR);
        }
        markdownWriter.write(MarkdownSyntax.LINE_BREAK);
    }

    private static String rowText(TableBorder table, int rowNumber) {
        StringBuilder text = new StringBuilder();
        TableBorderRow row = table.getRow(rowNumber);
        for (int colNumber = 0; colNumber < table.getNumberOfColumns(); colNumber++) {
            for (IObject object : row.getCell(colNumber).getContents()) {
                if (object instanceof SemanticTextNode) {
                    text.append(((SemanticTextNode) object).getValue()).append('|');
                }
            }
        }
        return text.toString().replaceAll("\\s+", " ").trim();
    }

    protected void writeContents(List<IObject> contents, boolean isTable) throws IOException {
        boolean wroteAnyContent = false;
        // Unsupported contents (a cell's divider lines) are skipped, so the last one
        // written decides where the cell ends, not the last one in the list.
        int lastSupported = -1;
        for (int i = contents.size() - 1; i >= 0; i--) {
            if (isSupportedContent(contents.get(i))) {
                lastSupported = i;
                break;
            }
        }
        for (int i = 0; i < contents.size(); i++) {
            IObject content = contents.get(i);
            if (!isSupportedContent(content)) {
                continue;
            }
            this.write(content);
            boolean isLastContent = i == lastSupported;
            if (!isTable || !isLastContent) {
                writeContentsSeparator();
            }
            wroteAnyContent = true;
        }
        if (!wroteAnyContent && isTable) {
            writeSpace();
        }
    }

    protected void writeParagraph(SemanticParagraph textNode) throws IOException {
        if (!isInsideTable() && isFootnoteSized(textNode.getFontSize())) {
            String value = GeneratorUtils.getTextFromTextNode(textNode, OutputType.MD);
            if (NOTE_PARAGRAPH.matcher(value.trim()).find() && writeFootnoteDefinition(value)) {
                return;
            }
        }
        writeSemanticTextNode(textNode);
    }

    /**
     * A margin annotation (a textbook's "1st point of refutation..." callout, or the
     * leader-line digit connecting one to its highlighted body passage) is rendered as
     * a blockquote instead of running prose, so it reads as the aside it is rather than
     * splicing into the middle of a paragraph or list - the defect
     * {@link org.opendataloader.pdf.processors.MarginAnnotationProcessor} exists to fix.
     * Its content is never more than a short phrase in practice; any embedded line break
     * is flattened to a space rather than risk breaking the blockquote across lines.
     */
    protected void writeAnnotation(MarginAnnotation annotation) throws IOException {
        markdownWriter.write(MarkdownSyntax.BLOCKQUOTE);
        String value = GeneratorUtils.getTextFromTextNode(annotation, OutputType.MD);
        value = value.replace(MarkdownSyntax.LINE_BREAK, MarkdownSyntax.SPACE);
        markdownWriter.write(getCorrectMarkdownString(value));
    }

    protected void writeHeading(SemanticHeading heading) throws IOException {
        if (!isInsideTable()) {
            // Cap heading level to 1-6 per Markdown specification
            int headingLevel = Math.min(6, Math.max(1, heading.getHeadingLevel()));
            for (int i = 0; i < headingLevel; i++) {
                markdownWriter.write(MarkdownSyntax.HEADING_LEVEL);
            }
            markdownWriter.write(MarkdownSyntax.SPACE);
        }
        writeSemanticTextNode(heading);
    }

    protected void enterTable() {
        tableNesting++;
    }

    protected void leaveTable() {
        if (tableNesting > 0) {
            tableNesting--;
        }
    }

    protected boolean isInsideTable() {
        return tableNesting > 0;
    }

    protected String getLineBreak() {
        if (isInsideTable()) {
            return MarkdownSyntax.HTML_LINE_BREAK_TAG;
        } else {
            return MarkdownSyntax.LINE_BREAK;
        }
    }

    protected void writeLineBreak() throws IOException {
        markdownWriter.write(getLineBreak());
    }

    protected void writeSpace() throws IOException {
        markdownWriter.write(MarkdownSyntax.SPACE);
    }

    /**
     * Escapes only what Markdown actually reserves.
     *
     * <p>This used to convert '&amp;', '&lt;' and '&gt;' to HTML entities. Markdown gives
     * none of them that meaning: '&amp;' is an ordinary character, and '&gt;' only starts
     * a blockquote at the beginning of a line. Escaping them all corrupted
     * ordinary text for the consumers this output mainly serves — the ones that
     * read the Markdown as text rather than rendering it to HTML — so "R&amp;D"
     * arrived as "R&amp;amp;D". It also double-escaped any entity the PDF already
     * contained, turning "&amp;amp;" into "&amp;amp;amp;".
     *
     * <p>A '&lt;' that could open a tag is still escaped, because raw HTML in
     * Markdown reaches a renderer intact. A backslash is used rather than an
     * entity: CommonMark renders it as a literal '&lt;' and it leaves the text
     * readable.
     */
    protected String getCorrectMarkdownString(String value) {
        if (value == null) {
            return "";
        }
        String sanitized = value.replace("\u0000", "");
        sanitized = TAG_OPENING.matcher(sanitized).replaceAll(Matcher.quoteReplacement("\\<"));
        return resolveFootnoteMarkers(sanitized);
    }

    public static void getTextFromLineForMarkdown(TextLine line, StringBuilder stringBuilder) {
        boolean first = true;
        TextChunk previous = null;
        for (TextChunk chunk : line.getTextChunks()) {
            String value = chunk.getValue();
            // Matches the space the semantic layer inserts between chunks on a line that
            // don't already carry one at the boundary (SemanticTextNode.getValue()'s own
            // join) - without it, a line split into more than one chunk, e.g. by a font or
            // color change, glued the two spans together.
            if (!first && GeneratorUtils.needsChunkSeparator(stringBuilder, value)) {
                stringBuilder.append(' ');
            }
            if (!first && isFootnoteMarker(chunk, previous)) {
                while (stringBuilder.length() > 0 && stringBuilder.charAt(stringBuilder.length() - 1) == ' ') {
                    stringBuilder.setLength(stringBuilder.length() - 1);
                }
                stringBuilder.append(FOOTNOTE_MARKER_START).append(value.trim()).append(FOOTNOTE_MARKER_END);
                previous = chunk;
                continue;
            }
            if (chunk.getIsStrikethroughText()) {
                stringBuilder.append(strikethroughTextMD);
            }
            stringBuilder.append(value);
            if (chunk.getIsStrikethroughText()) {
                stringBuilder.append(strikethroughTextMD);
            }
            first = false;
            if (value != null && !value.isBlank()) {
                previous = chunk;
            }
        }
    }

    static final char FOOTNOTE_MARKER_START = '\u0001';
    static final char FOOTNOTE_MARKER_END = '\u0002';
    private static final Pattern FOOTNOTE_MARKER_VALUE = Pattern.compile("\\s*\\d{1,3}\\s*");
    /** A note reference is set clearly smaller than the text it follows ... */
    private static final double MAX_FOOTNOTE_MARKER_SIZE_RATIO = 0.8;
    /** ... and raised: its baseline sits at least this share of the text size higher. */
    private static final double MIN_FOOTNOTE_MARKER_RISE = 0.15;

    /**
     * A superscript note reference ("...in peace or war."<sup>1</sup>): one to three digits,
     * smaller than the text right before it and on a raised baseline. Rendered as a
     * Markdown footnote reference instead of a bare number spaced off from the text
     * ("war.” 1").
     */
    static boolean isFootnoteMarker(TextChunk chunk, TextChunk previous) {
        if (previous == null || chunk.getValue() == null
                || !FOOTNOTE_MARKER_VALUE.matcher(chunk.getValue()).matches()) {
            return false;
        }
        String before = previous.getValue() == null ? "" : previous.getValue().stripTrailing();
        if (before.isEmpty()) {
            return false;
        }
        char last = before.charAt(before.length() - 1);
        if (!(Character.isLetter(last) || ".,;:)”’\"'?!".indexOf(last) >= 0)) {
            return false;
        }
        double size = previous.getFontSize();
        return size > 0 && chunk.getFontSize() <= size * MAX_FOOTNOTE_MARKER_SIZE_RATIO
                && chunk.getBaseLine() - previous.getBaseLine() >= size * MIN_FOOTNOTE_MARKER_RISE;
    }

    @Override
    public void close() throws IOException {
        if (markdownWriter != null) {
            markdownWriter.close();
        }
    }
}
