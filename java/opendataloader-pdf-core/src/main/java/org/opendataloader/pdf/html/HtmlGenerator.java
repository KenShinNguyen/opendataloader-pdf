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
package org.opendataloader.pdf.html;

import org.opendataloader.pdf.api.Config;
import org.opendataloader.pdf.containers.StaticLayoutContainers;
import org.opendataloader.pdf.entities.SemanticFormula;
import org.opendataloader.pdf.entities.EnrichedImageChunk;
import org.opendataloader.pdf.entities.SemanticPicture;
import org.opendataloader.pdf.markdown.MarkdownSyntax;
import org.opendataloader.pdf.utils.TableOrientation;
import org.opendataloader.pdf.utils.Base64ImageUtils;
import org.opendataloader.pdf.utils.GeneratorUtils;
import org.opendataloader.pdf.utils.ImagesUtils;
import org.opendataloader.pdf.utils.OutputType;
import org.verapdf.wcag.algorithms.entities.*;
import org.verapdf.wcag.algorithms.entities.content.*;
import org.verapdf.wcag.algorithms.entities.lists.ListItem;
import org.verapdf.wcag.algorithms.entities.lists.PDFList;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderCell;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;

import org.verapdf.as.ASAtom;
import org.verapdf.cos.COSDictionary;
import org.verapdf.cos.COSObjType;
import org.verapdf.cos.COSObject;
import org.verapdf.gf.model.impl.cos.GFCosInfo;
import org.verapdf.tools.StaticResources;
import java.util.IllformedLocaleException;
import java.util.Locale;
import java.util.regex.Pattern;
import java.io.Closeable;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Generates HTML output from PDF document content.
 * Converts semantic elements like paragraphs, headings, tables, and images into HTML format.
 */
public class HtmlGenerator implements Closeable {

    /** Logger for this class. */
    protected static final Logger LOGGER = Logger.getLogger(HtmlGenerator.class.getCanonicalName());

    /** The language tag of a document whose language is not known (BCP 47, "undetermined"). */
    private static final String UNDETERMINED_LANGUAGE = "und";
    /**
     * A language tag that starts with a language subtag of two or three letters (ISO 639). The syntax of
     * BCP 47 also allows language subtags of four to eight letters, but none are registered, so a value
     * such as {@code English} is a name, not a language tag.
     */
    private static final Pattern LANGUAGE_TAG_START = Pattern.compile("[A-Za-z]{2,3}(-.*)?");
    /**
     * Characters that a title cannot show: bidirectional controls, which can make a browser tab show
     * a reversed name, soft hyphens, the combining grapheme joiner, zero width spaces, invisible operators,
     * interlinear annotation characters, and noncharacters. Other format characters stay, because scripts
     * and emoji need them.
     */
    private static final Pattern TITLE_INVISIBLE_CHARACTERS = Pattern.compile("[\\u00AD\\u034F\\u061C\\u200B"
        + "\\u200E\\u200F\\u202A-\\u202E\\u2060-\\u2064\\u2066-\\u2069\\uFEFF\\uFFF9-\\uFFFB"
        + "\\uFDD0-\\uFDEF" + lastTwoCodePointsOfEachPlane() + "]");
    /** Characters that are visible only with another character: marks and joiners. */
    private static final Pattern TITLE_JOINING_CHARACTERS = Pattern.compile("[\\p{M}\\u200C\\u200D]");
    /**
     * Control characters and white space, also the Unicode space and separator characters such as
     * U+00A0, which {@code \s} does not match: the title is one line.
     */
    private static final Pattern TITLE_SPACE = Pattern.compile("[\\p{Cc}\\p{Z}\\s]+");
    // The fork has no string-level fail-closed sanitizer. With --sanitize, never
    // expose a PDF metadata title that may contain unfiltered personal data.
    private final boolean suppressMetadataTitle;

    /** Writer for the HTML output file. */
    protected final FileWriter htmlWriter;
    /** Name of the input PDF file. */
    protected final String pdfFileName;
    /** Absolute path to the input PDF file. */
    protected final Path pdfFilePath;
    /** Name of the output HTML file. */
    protected final String htmlFileName;
    /** Absolute path to the output HTML file. */
    protected final Path htmlFilePath;
    /** Current table nesting level for tracking nested tables. */
    protected int tableNesting = 0;
    /** String to insert between pages in HTML output. */
    protected String htmlPageSeparator = "";
    /**
     * Page numbers (1-based) selected by --pages; an empty set means all pages.
     * Sourced from the raw {@link Config#getPageNumbers()} list (not the
     * validated set built by {@code DocumentProcessor.getValidPageNumbers}).
     * Safe to compare against {@code pageNumber + 1} because the surrounding
     * loop is bounded by the document's actual page count, so out-of-range
     * values from the raw list are never tested for membership.
     */
    protected final Set<Integer> selectedPageNumbers;
    /** Whether to embed images as Base64 data URIs. */
    protected boolean embedImages = false;
    /** Format for extracted images (png or jpeg). */
    protected String imageFormat = Config.IMAGE_FORMAT_PNG;
    /** Whether to include page headers and footers in output. */
    protected boolean includeHeaderFooter = false;
    /** Opening tag for strikethrough text*/
    protected static final String strikethroughTextHtmlOpeningTag = "<del>";
    /** Closing tag for strikethrough text*/
    protected static final String strikethroughTextHtmlClosingTag = "</del>";;

    /**
     * Creates a new HtmlGenerator for the specified PDF file.
     *
     * @param inputPdf the input PDF file
     * @param config the configuration settings
     * @throws IOException if unable to create the output file
     */
    public HtmlGenerator(File inputPdf, Config config) throws IOException {
        this.suppressMetadataTitle = config.getFilterConfig().isFilterSensitiveData();
        this.pdfFileName = inputPdf.getName();
        this.pdfFilePath = inputPdf.toPath().toAbsolutePath();
        this.htmlFileName = pdfFileName.substring(0, pdfFileName.length() - 3) + "html";
        this.htmlFilePath = Path.of(config.getOutputFolder(), htmlFileName);
        this.htmlWriter = new FileWriter(htmlFilePath.toFile(), StandardCharsets.UTF_8);
        this.htmlPageSeparator = escapeHtmlAttribute(config.getHtmlPageSeparator());
        this.selectedPageNumbers = new HashSet<>(config.getPageNumbers());
        this.embedImages = config.isEmbedImages();
        this.imageFormat = config.getImageFormat();
        this.includeHeaderFooter = config.isIncludeHeaderFooter();
    }

    /**
     * Writes the document contents to HTML format.
     *
     * @param contents the document contents organized by page
     */
    public void writeToHtml(List<List<IObject>> contents) {
        try {
            htmlWriter.write("<!DOCTYPE html>\n");
            htmlWriter.write("<html lang=\"" + escapeHtmlAttribute(getDocumentLanguage()) + "\">\n<head>\n<meta charset=\"utf-8\">\n");
            htmlWriter.write("<title>" + escapeHtmlText(getDocumentTitle()) + "</title>\n");
            htmlWriter.write("</head>\n<body>\n");

            for (int pageNumber = 0; pageNumber < StaticContainers.getDocument().getNumberOfPages(); pageNumber++) {
                if (selectedPageNumbers.isEmpty() || selectedPageNumbers.contains(pageNumber + 1)) {
                    writePageSeparator(pageNumber);
                }
                for (IObject content : contents.get(pageNumber)) {
                    this.write(content);
                }
            }

            htmlWriter.write("\n</body>\n</html>");
            LOGGER.log(Level.INFO, "Created {0}", htmlFilePath);
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Unable to create html output: " + e.getMessage());
        }
    }

    /**
     * Returns the language of the document, for the {@code lang} attribute of the {@code html} element.
     * This is the {@code /Lang} of the document catalog. If the document has no {@code /Lang}, or the value
     * is not a well-formed language tag (BCP 47) that starts with a language subtag of two or three letters,
     * the language is {@code und} (undetermined).
     *
     * @return the language tag, never {@code null}
     */
    protected String getDocumentLanguage() {
        try {
            String language = StaticResources.getDocument().getCatalog().getStringKey(ASAtom.LANG);
            if (language != null && !language.isBlank()) {
                language = language.strip();
                new Locale.Builder().setLanguageTag(language);
                if (LANGUAGE_TAG_START.matcher(language).matches()) {
                    return language;
                }
            }
        } catch (IllformedLocaleException e) {
            LOGGER.log(Level.FINE, "The language of the document is not a well-formed language tag");
        } catch (RuntimeException e) {
            LOGGER.log(Level.FINE, "Unable to read the language of the document: " + e.getMessage());
        }
        return UNDETERMINED_LANGUAGE;
    }

    /** Use one safe, readable metadata title, or the same filename fallback as before. */
    private String getDocumentTitle() {
        String title = suppressMetadataTitle ? "" : readTitle();
        return title.isEmpty() ? pdfFileName : title;
    }

    private static String readTitle() {
        try {
            COSObject object = StaticResources.getDocument().getDocument().getTrailer().getKey(ASAtom.INFO);
            GFCosInfo info = new GFCosInfo((COSDictionary)
                (object != null && object.getType() == COSObjType.COS_DICT
                    ? object.getDirectBase() : COSDictionary.construct().get()));
            String title = cleanTitle(info.getTitle());
            return title.isEmpty() ? cleanTitle(info.getXMPTitle()) : title;
        } catch (RuntimeException e) {
            LOGGER.log(Level.FINE, "Unable to read the title of the document: " + e.getMessage());
            return "";
        }
    }

    /** The noncharacters U+FFFE and U+FFFF of each of the 17 planes, as a part of a character class. */
    private static String lastTwoCodePointsOfEachPlane() {
        StringBuilder characters = new StringBuilder();
        for (int plane = 0; plane <= 16; plane++) {
            characters.append(String.format("\\x{%X}-\\x{%X}", plane * 0x10000 + 0xFFFE, plane * 0x10000 + 0xFFFF));
        }
        return characters.toString();
    }

    private static String cleanTitle(String title) {
        return title == null ? "" : oneLineTitle(TITLE_INVISIBLE_CHARACTERS.matcher(title).replaceAll(""));
    }

    private static String oneLineTitle(String title) {
        String line = TITLE_SPACE.matcher(title).replaceAll(" ").strip();
        return TITLE_JOINING_CHARACTERS.matcher(line).replaceAll("").isBlank() ? "" : line;
    }

    /**
     * Writes a page separator to the HTML output if configured.
     *
     * @param pageNumber the current page number (0-indexed)
     * @throws IOException if unable to write to the output
     */
    protected void writePageSeparator(int pageNumber) throws IOException {
        if (!htmlPageSeparator.isEmpty()) {
            htmlWriter.write(htmlPageSeparator.contains(Config.PAGE_NUMBER_STRING)
                ? htmlPageSeparator.replace(Config.PAGE_NUMBER_STRING, String.valueOf(pageNumber + 1))
                : htmlPageSeparator);
            htmlWriter.write("\n");
        }
    }

    /**
     * Writes a single content object to the HTML output.
     *
     * @param object the content object to write
     * @throws IOException if unable to write to the output
     */
    protected void write(IObject object) throws IOException {
        if (object instanceof SemanticHeaderOrFooter) {
            if (includeHeaderFooter) {
                writeHeaderOrFooter((SemanticHeaderOrFooter) object);
            }
            return;
        } else if (object instanceof SemanticPicture) {
            writePicture((SemanticPicture) object);
        } else if (object instanceof ImageChunk) {
            writeImage((ImageChunk) object);
        } else if (object instanceof SemanticFormula) {
            writeFormula((SemanticFormula) object);
        } else if (object instanceof SemanticHeading) {
            writeHeading((SemanticHeading) object);
        } else if (object instanceof SemanticParagraph) {
            writeParagraph((SemanticParagraph) object);
        } else if (object instanceof SemanticTextNode) {
            writeSemanticTextNode((SemanticTextNode) object);
        } else if (object instanceof TableBorder) {
            writeTable((TableBorder) object);
        } else if (object instanceof PDFList) {
            writeList((PDFList) object);
        } else if (object instanceof SemanticTOC) {
            writeTOC((SemanticTOC) object);
        } else {
            return;
        }

        if (!isInsideTable()) {
            htmlWriter.write(HtmlSyntax.HTML_LINE_BREAK);
        }
    }

    /**
     * Writes a header or footer element to the HTML output.
     *
     * @param headerOrFooter the header or footer to write
     * @throws IOException if unable to write to the output
     */
    protected void writeHeaderOrFooter(SemanticHeaderOrFooter headerOrFooter) throws IOException {
        for (IObject content : headerOrFooter.getContents()) {
            write(content);
        }
    }

    /**
     * Writes a formula element to the HTML output using MathJax-compatible markup.
     *
     * @param formula the formula to write
     * @throws IOException if unable to write to the output
     */
    protected void writeFormula(SemanticFormula formula) throws IOException {
        htmlWriter.write(HtmlSyntax.HTML_MATH_DISPLAY_TAG);
        htmlWriter.write("\\[");
        htmlWriter.write(escapeHtmlText(formula.getLatex()));
        htmlWriter.write("\\]");
        htmlWriter.write(HtmlSyntax.HTML_MATH_DISPLAY_CLOSE_TAG);
        htmlWriter.write(HtmlSyntax.HTML_LINE_BREAK);
    }

    /**
     * Writes an image element to the HTML output.
     *
     * @param image the image chunk to write
     */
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
                    imageSource = relativePath;
                }
                if (imageSource != null) {
                    String escapedSource = escapeHtmlAttribute(imageSource);
                    // Empty alt is correct HTML for "missing description": screen
                    // readers skip it, and our evidence-report flags it as
                    // alt_source="missing". Never synthesize "figureN".
                    String altText = (image instanceof EnrichedImageChunk && ((EnrichedImageChunk) image).hasDescription())
                            ? ((EnrichedImageChunk) image).sanitizeDescription()
                            : "";
                    String imageString = String.format("<img src=\"%s\" alt=\"%s\">", escapedSource, escapeHtmlAttribute(altText));
                    htmlWriter.write(imageString);
                    htmlWriter.write(HtmlSyntax.HTML_LINE_BREAK);
                }
            }
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Unable to write image for html output: " + e.getMessage());
        }
    }

    /**
     * Writes a SemanticPicture element with figure/figcaption for description.
     *
     * @param picture the picture to write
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
                    imageSource = relativePath;
                }
                if (imageSource != null) {
                    String altText = picture.hasDescription()
                            ? picture.sanitizeDescription()
                            : "";
                    String escapedSource = escapeHtmlAttribute(imageSource);

                    htmlWriter.write(HtmlSyntax.HTML_FIGURE_TAG);
                    htmlWriter.write(HtmlSyntax.HTML_LINE_BREAK);
                    String imageString = String.format("<img src=\"%s\" alt=\"%s\">", escapedSource, escapeHtmlAttribute(altText));
                    htmlWriter.write(imageString);
                    htmlWriter.write(HtmlSyntax.HTML_LINE_BREAK);
                    htmlWriter.write(HtmlSyntax.HTML_FIGURE_CLOSE_TAG);
                    htmlWriter.write(HtmlSyntax.HTML_LINE_BREAK);
                }
            }
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Unable to write picture for html output: " + e.getMessage());
        }
    }

    /**
     * Writes a list element to the HTML output.
     *
     * @param list the PDF list to write
     * @throws IOException if unable to write to the output
     */
    protected void writeList(PDFList list) throws IOException {
        htmlWriter.write(HtmlSyntax.HTML_UNORDERED_LIST_TAG);
        htmlWriter.write(HtmlSyntax.HTML_LINE_BREAK);
        for (ListItem item : list.getListItems()) {
            htmlWriter.write(HtmlSyntax.HTML_LIST_ITEM_TAG);

            htmlWriter.write(HtmlSyntax.HTML_PARAGRAPH_TAG);
            String value = GeneratorUtils.getTextFromLines(item.getLines(), OutputType.HTML);
            htmlWriter.write(value);
            htmlWriter.write(HtmlSyntax.HTML_PARAGRAPH_CLOSE_TAG);

            for (IObject object : item.getContents()) {
                write(object);
            }
            htmlWriter.write(HtmlSyntax.HTML_LIST_ITEM_CLOSE_TAG);
            htmlWriter.write(HtmlSyntax.HTML_LINE_BREAK);
        }
        htmlWriter.write(HtmlSyntax.HTML_UNORDERED_LIST_CLOSE_TAG);
        htmlWriter.write(HtmlSyntax.HTML_LINE_BREAK);
    }

    protected void writeTOC(SemanticTOC toc) throws IOException {
        htmlWriter.write(HtmlSyntax.HTML_UNORDERED_LIST_TAG);
        htmlWriter.write(HtmlSyntax.HTML_LINE_BREAK);
        for (IObject item : toc.getTOCItems()) {
            if (item instanceof SemanticTOC) {
                htmlWriter.write(HtmlSyntax.HTML_LIST_ITEM_TAG);
                htmlWriter.write(HtmlSyntax.HTML_LINE_BREAK);
                writeTOC((SemanticTOC) item);
                htmlWriter.write(HtmlSyntax.HTML_LIST_ITEM_CLOSE_TAG);
            } else if (item instanceof SemanticTOCI) {
                SemanticTOCI tocItem = (SemanticTOCI) item;
                htmlWriter.write(HtmlSyntax.HTML_LIST_ITEM_TAG);
                htmlWriter.write(HtmlSyntax.HTML_PARAGRAPH_TAG);
                String value = GeneratorUtils.getTextFromLines(tocItem.getLines(), OutputType.HTML);
                htmlWriter.write(value);
                htmlWriter.write(HtmlSyntax.HTML_PARAGRAPH_CLOSE_TAG);
                for (IObject object : tocItem.getContents()) {
                    write(object);
                }
                htmlWriter.write(HtmlSyntax.HTML_LIST_ITEM_CLOSE_TAG);
            }
            htmlWriter.write(HtmlSyntax.HTML_LINE_BREAK);
        }
        htmlWriter.write(HtmlSyntax.HTML_UNORDERED_LIST_CLOSE_TAG);
        htmlWriter.write(HtmlSyntax.HTML_LINE_BREAK);
    }

    /**
     * Writes a semantic text node as a figure caption to the HTML output.
     *
     * @param textNode the text node to write
     * @throws IOException if unable to write to the output
     */
    protected void writeSemanticTextNode(SemanticTextNode textNode) throws IOException {
        htmlWriter.write(HtmlSyntax.HTML_FIGURE_CAPTION_TAG);
        htmlWriter.write(GeneratorUtils.getTextFromTextNode(textNode, OutputType.HTML));
        htmlWriter.write(HtmlSyntax.HTML_FIGURE_CAPTION_CLOSE_TAG);
        htmlWriter.write(HtmlSyntax.HTML_LINE_BREAK);
    }

    /**
     * Writes a table element to the HTML output.
     *
     * @param table the table border to write
     * @throws IOException if unable to write to the output
     */
    private static boolean hasSpanningCells(TableBorder table) {
        for (int row = 0; row < table.getNumberOfRows(); row++) {
            for (int col = 0; col < table.getNumberOfColumns(); col++) {
                TableBorderCell cell = table.getRow(row).getCell(col);
                if (cell.getRowNumber() != row || cell.getColNumber() != col) {
                    return true;
                }
            }
        }
        return false;
    }

    protected void writeTable(TableBorder table) throws IOException {
        enterTable();
        htmlWriter.write(HtmlSyntax.HTML_TABLE_TAG);
        htmlWriter.write(HtmlSyntax.HTML_LINE_BREAK);
        // A table printed sideways is read in its own orientation; with merged cells the
        // spans would have to be re-derived too, so those keep the page grid.
        int orientation = hasSpanningCells(table) ? TableOrientation.UPRIGHT : TableOrientation.of(table);
        int rows = TableOrientation.readRows(orientation, table);
        int columns = TableOrientation.readColumns(orientation, table);
        for (int readRow = 0; readRow < rows; readRow++) {
            htmlWriter.write(HtmlSyntax.HTML_TABLE_ROW_TAG);
            htmlWriter.write(HtmlSyntax.HTML_LINE_BREAK);
            for (int readColumn = 0; readColumn < columns; readColumn++) {
                int rowNumber = TableOrientation.pageRow(orientation, table, readRow, readColumn);
                int colNumber = TableOrientation.pageColumn(orientation, table, readRow, readColumn);
                TableBorderCell cell = table.getRow(rowNumber).getCell(colNumber);
                if (cell.getRowNumber() == rowNumber && cell.getColNumber() == colNumber) {
                    writeCellTag(cell);
                    List<IObject> contents = cell.getContents();
                    if (!contents.isEmpty()) {
                        for (IObject contentItem : contents) {
                            this.write(contentItem);
                        }
                    }
                    if (cell.isHeaderCell()) {
                        htmlWriter.write(HtmlSyntax.HTML_TABLE_HEADER_CLOSE_TAG);
                    } else {
                        htmlWriter.write(HtmlSyntax.HTML_TABLE_CELL_CLOSE_TAG);
                    }
                    htmlWriter.write(HtmlSyntax.HTML_LINE_BREAK);
                }
            }

            htmlWriter.write(HtmlSyntax.HTML_TABLE_ROW_CLOSE_TAG);
            htmlWriter.write(HtmlSyntax.HTML_LINE_BREAK);
        }

        htmlWriter.write(HtmlSyntax.HTML_TABLE_CLOSE_TAG);
        htmlWriter.write(HtmlSyntax.HTML_LINE_BREAK);
        leaveTable();
    }

    /**
     * Writes a paragraph element to the HTML output.
     *
     * @param paragraph the semantic paragraph to write
     * @throws IOException if unable to write to the output
     */
    protected void writeParagraph(SemanticParagraph paragraph) throws IOException {
        double paragraphIndent = paragraph.getColumns().get(0).getBlocks().get(0).getFirstLineIndent();

        htmlWriter.write(HtmlSyntax.HTML_PARAGRAPH_TAG);
        if (paragraphIndent > 0) {
            htmlWriter.write(HtmlSyntax.HTML_INDENT);
        }
        String paragraphValue = GeneratorUtils.getTextFromTextNode(paragraph, OutputType.HTML);

        if (isInsideTable() && StaticContainers.isKeepLineBreaks()) {
            paragraphValue = paragraphValue.replace(HtmlSyntax.HTML_LINE_BREAK, HtmlSyntax.HTML_LINE_BREAK_TAG);
        }

        htmlWriter.write(paragraphValue);
        htmlWriter.write(HtmlSyntax.HTML_PARAGRAPH_CLOSE_TAG);
        htmlWriter.write(HtmlSyntax.HTML_LINE_BREAK);
    }

    /**
     * Writes a heading element to the HTML output.
     *
     * @param heading the semantic heading to write
     * @throws IOException if unable to write to the output
     */
    protected void writeHeading(SemanticHeading heading) throws IOException {
        int headingLevel = Math.min(6, Math.max(1, heading.getHeadingLevel()));
        htmlWriter.write("<h" + headingLevel + ">");
        htmlWriter.write(GeneratorUtils.getTextFromTextNode(heading, OutputType.HTML));
        htmlWriter.write("</h" + headingLevel + ">");
        htmlWriter.write(HtmlSyntax.HTML_LINE_BREAK);
    }

    private void writeCellTag(TableBorderCell cell) throws IOException {
        String tag = cell.isHeaderCell() ? "<th" : "<td";
        StringBuilder cellTag = new StringBuilder(tag);
        int colSpan = cell.getColSpan();
        if (colSpan != 1) {
            cellTag.append(" colspan=\"").append(colSpan).append("\"");
        }

        int rowSpan = cell.getRowSpan();
        if (rowSpan != 1) {
            cellTag.append(" rowspan=\"").append(rowSpan).append("\"");
        }
        cellTag.append(">");
        htmlWriter.write(cellTag.toString());
    }

    /**
     * Increments the table nesting level when entering a table.
     */
    protected void enterTable() {
        tableNesting++;
    }

    /**
     * Decrements the table nesting level when leaving a table.
     */
    protected void leaveTable() {
        if (tableNesting > 0) {
            tableNesting--;
        }
    }

    /**
     * Checks whether currently writing inside a table.
     *
     * @return true if inside a table, false otherwise
     */
    protected boolean isInsideTable() {
        return tableNesting > 0;
    }

    /**
     * Escapes special characters for use in HTML attributes.
     * Handles quotes, ampersands, less-than, greater-than, and newlines.
     *
     * @param value the string to escape
     * @return the escaped string safe for HTML attribute values
     */
    protected static String escapeHtmlAttribute(String value) {
        if (value == null) {
            return "";
        }
        value = escapeHtmlText(value);
        return value
            .replace("\"", "&quot;")
            .replace("\n", " ")
            .replace("\r", "");
    }

    protected static String escapeHtmlText(String value) {
        if (value == null) {
            return "";
        }
        return value
            .replace("\u0000", "")
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;");
    }

    public static void getTextFromLineForHTML(TextLine line, StringBuilder stringBuilder) {
        boolean first = true;
        for (TextChunk chunk : line.getTextChunks()) {
            String value = chunk.getValue();
            // Matches the space the semantic layer inserts between chunks on a line that
            // don't already carry one at the boundary (SemanticTextNode.getValue()'s own
            // join) - without it, a line split into more than one chunk, e.g. by a font or
            // color change, glued the two spans together.
            if (!first && GeneratorUtils.needsChunkSeparator(stringBuilder, value)) {
                stringBuilder.append(' ');
            }
            String style = getTextStyle(chunk);
            if (!style.isEmpty()) {
                String styleAttribute = String.format(HtmlSyntax.HTML_STYLE_ATTRIBUTE, style.trim());
                stringBuilder.append(String.format(HtmlSyntax.HTML_SPAN_START_TAG, styleAttribute));
                stringBuilder.append(escapeHtmlText(value));
                stringBuilder.append(HtmlSyntax.HTML_SPAN_CLOSE_TAG);
            } else {
                stringBuilder.append(escapeHtmlText(value));
            }
            first = false;
        }
    }

    private static String getTextStyle(TextChunk chunk) {
        StringBuilder style = new StringBuilder();
        if (chunk.getIsStrikethroughText() || chunk.getIsUnderlinedText()) {
            style.append(String.format(HtmlSyntax.HTML_TEXT_DECORATION_STYLE_PROPERTY,
                (chunk.getIsStrikethroughText() ? HtmlSyntax.HTML_STRIKETHROUGH_VALUE : "") +
                    (chunk.getIsUnderlinedText() ? HtmlSyntax.HTML_UNDERLINE_VALUE : "")));
        }
        return style.toString();
    }

    @Override
    public void close() throws IOException {
        if (htmlWriter != null) {
            htmlWriter.close();
        }
    }
}
