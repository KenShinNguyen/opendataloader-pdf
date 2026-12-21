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

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.interactive.action.PDActionURI;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.PDSignature;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDCheckBox;
import org.apache.pdfbox.pdmodel.interactive.form.PDChoice;
import org.apache.pdfbox.pdmodel.interactive.form.PDField;
import org.apache.pdfbox.pdmodel.interactive.form.PDPushButton;
import org.apache.pdfbox.pdmodel.interactive.form.PDRadioButton;
import org.apache.pdfbox.pdmodel.interactive.form.PDSignatureField;
import org.apache.pdfbox.pdmodel.interactive.form.PDTerminalField;
import org.apache.pdfbox.pdmodel.interactive.form.PDTextField;
import org.apache.pdfbox.text.PDFTextStripperByArea;
import org.opendataloader.pdf.api.Config;
import org.opendataloader.pdf.utils.SanitizationRule;

import java.awt.geom.Rectangle2D;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a PDF stores beside its page text: the addresses behind links, the values of form
 * fields, and reviewers' comments and highlights. None of it is part of the page content
 * the rest of the pipeline reads, so without this the Markdown silently lacks it.
 *
 * <p>A link goes onto its own words when they occur exactly once in the page's Markdown.
 * Everything that cannot be placed with certainty is listed under the page instead.
 */
final class MarkdownAnnotations {

    private static final Logger LOGGER = Logger.getLogger(MarkdownAnnotations.class.getCanonicalName());
    private static final Pattern LINK_SCHEME = Pattern.compile("(?i)(?:https?|ftp|mailto|tel):.+");
    /** Text a link must not be put into: other links, images, notes, code, tags and headings. */
    private static final Pattern PROTECTED = Pattern.compile(
            "!?\\[(?:\\\\.|[^\\]\\\\])*\\]\\((?:<[^>\\n]*>|[^)\\n]*)\\)|\\[\\^[^\\]]+\\]:?|`[^`\\n]*`"
                    + "|<!--.*?-->|</?[a-zA-Z][^>\\n]*>|(?m:^#{1,6} .*$)|https?://\\S+");
    /** How far (pt) a clickable area may cut into the first letter it covers. */
    private static final float EDGE_TOLERANCE = 1f;

    static final class Link {
        final String uri;
        final String text;

        Link(String uri, String text) {
            this.uri = uri;
            this.text = text;
        }
    }

    static final class Page {
        final List<Link> links = new ArrayList<>();
        final List<String> fields = new ArrayList<>();
        final List<String> comments = new ArrayList<>();
    }

    private final boolean inline;
    private final List<SanitizationRule> rules;
    private final List<Page> pages = new ArrayList<>();

    MarkdownAnnotations(Config config) {
        this.inline = Config.ANNOTATION_OUTPUT_INLINE.equals(config.getAnnotationOutput());
        this.rules = config.getFilterConfig().isFilterSensitiveData()
                ? config.getFilterConfig().getFilterRules() : List.of();
    }

    /** Reads the pages in {@code selected} (1-based), or all of them when it is empty. */
    void read(String file, String password, Set<Integer> selected) {
        try (PDDocument document = Loader.loadPDF(new File(file), password == null ? "" : password)) {
            Map<COSDictionary, PDField> fields = fieldsByWidget(document);
            Set<PDField> written = Collections.newSetFromMap(new IdentityHashMap<>());
            for (int number = 1; number <= document.getNumberOfPages(); number++) {
                Page page = new Page();
                pages.add(page);
                if (selected.isEmpty() || selected.contains(number)) {
                    readPage(document.getPage(number - 1), page, fields, written);
                }
            }
        } catch (IOException | RuntimeException exception) {
            LOGGER.log(Level.WARNING, "Links, form fields and comments could not be read: "
                    + exception.getMessage());
        }
    }

    private static Map<COSDictionary, PDField> fieldsByWidget(PDDocument document) {
        Map<COSDictionary, PDField> result = new IdentityHashMap<>();
        // Null skips PDFBox's fix-ups, which rebuild appearances this does not need.
        PDAcroForm form = document.getDocumentCatalog().getAcroForm(null);
        if (form != null) {
            for (PDField field : form.getFieldTree()) {
                if (field instanceof PDTerminalField) {
                    field.getWidgets().forEach(widget -> result.put(widget.getCOSObject(), field));
                }
            }
        }
        return result;
    }

    private void readPage(PDPage source, Page page, Map<COSDictionary, PDField> fields, Set<PDField> written)
            throws IOException {
        PDAnnotationLink previous = null;
        for (PDAnnotation annotation : source.getAnnotations()) {
            // Text the reader of the PDF cannot see must not surface here either.
            if (annotation.isHidden() || annotation.isNoView() || !isOnPage(annotation, source)) {
                continue;
            }
            try {
                if (annotation instanceof PDAnnotationLink) {
                    addLink((PDAnnotationLink) annotation, previous, source, page.links);
                    previous = (PDAnnotationLink) annotation;
                } else if (annotation instanceof PDAnnotationWidget) {
                    PDField field = fields.get(annotation.getCOSObject());
                    String entry = field == null || !written.add(field) ? null : describe(field);
                    if (entry != null) {
                        page.fields.add(entry);
                    }
                } else if (annotation instanceof PDAnnotationMarkup) {
                    addComment((PDAnnotationMarkup) annotation, source, page.comments);
                }
            } catch (IOException | RuntimeException exception) {
                LOGGER.log(Level.FINE, "Skipped a malformed annotation", exception);
            }
        }
    }

    private static boolean isOnPage(PDAnnotation annotation, PDPage page) {
        PDRectangle area = annotation.getRectangle();
        PDRectangle crop = page.getCropBox();
        return area != null && area.getWidth() > 0 && area.getHeight() > 0
                && area.getLowerLeftX() < crop.getUpperRightX() && area.getUpperRightX() > crop.getLowerLeftX()
                && area.getLowerLeftY() < crop.getUpperRightY() && area.getUpperRightY() > crop.getLowerLeftY();
    }

    private static String address(PDAnnotationLink link) throws IOException {
        String uri = link != null && link.getAction() instanceof PDActionURI
                ? ((PDActionURI) link.getAction()).getURI() : null;
        return uri == null ? "" : uri;
    }

    /** A link wrapped over two lines is often stored as one annotation per line. */
    private static boolean continues(PDAnnotationLink previous, PDAnnotationLink link) throws IOException {
        if (!address(link).equals(address(previous))) {
            return false;
        }
        PDRectangle above = previous.getRectangle();
        PDRectangle below = link.getRectangle();
        double gap = above.getLowerLeftY() - below.getUpperRightY();
        return Math.abs(gap) < 0.75 * above.getHeight();
    }

    private void addLink(PDAnnotationLink link, PDAnnotationLink above, PDPage page, List<Link> links)
            throws IOException {
        String uri = clean(address(link));
        if (uri.isEmpty()) {
            return;
        }
        String text = textUnder(page, link.getRectangle(), link.getQuadPoints());
        Link previous = links.isEmpty() ? null : links.get(links.size() - 1);
        if (previous != null && !text.isEmpty() && !previous.text.isEmpty() && continues(above, link)) {
            links.set(links.size() - 1, new Link(uri, previous.text + " " + text));
        } else {
            links.add(new Link(uri, text));
        }
    }

    private void addComment(PDAnnotationMarkup markup, PDPage page, List<String> comments) throws IOException {
        String contents = markup.getContents() == null ? "" : clean(markup.getContents());
        String quoted = "";
        if (markup instanceof PDAnnotationTextMarkup) {
            quoted = textUnder(page, markup.getRectangle(), ((PDAnnotationTextMarkup) markup).getQuadPoints());
        }
        if (contents.isEmpty() && quoted.isEmpty()) {
            return;
        }
        StringBuilder entry = new StringBuilder(markup.getSubtype());
        String author = markup.getTitlePopup() == null ? "" : clean(markup.getTitlePopup());
        if (!author.isEmpty()) {
            entry.append(" (").append(author).append(')');
        }
        entry.append(':');
        if (!quoted.isEmpty()) {
            entry.append(" \u201C").append(quoted).append('\u201D');
        }
        if (!contents.isEmpty()) {
            entry.append(quoted.isEmpty() ? " " : " \u2014 ").append(contents);
        }
        comments.add("- " + escape(entry.toString()));
    }

    private String describe(PDField field) {
        if (field instanceof PDPushButton) {
            return null;
        }
        String label = field.getAlternateFieldName();
        label = clean(label == null || label.isBlank() ? field.getFullyQualifiedName() : label);
        if (field instanceof PDCheckBox) {
            return (((PDCheckBox) field).isChecked() ? "- [x] " : "- [ ] ") + escape(label);
        }
        String value;
        if (field instanceof PDTextField && ((PDTextField) field).isPassword()) {
            value = field.getValueAsString().isEmpty() ? "" : "(password)";
        } else if (field instanceof PDRadioButton) {
            value = ((PDRadioButton) field).getValue();
            value = "Off".equals(value) ? "" : value;
        } else if (field instanceof PDChoice) {
            value = String.join(", ", displayValues((PDChoice) field));
        } else if (field instanceof PDSignatureField) {
            PDSignature signature = ((PDSignatureField) field).getSignature();
            value = signature == null ? "" : signature.getName() == null ? "(signed)" : signature.getName();
        } else {
            value = field.getValueAsString();
        }
        value = clean(value == null ? "" : value);
        return ("- " + escape(label) + ": " + escape(value)).stripTrailing();
    }

    /** What the list shows ("Viet Nam"), not the code it submits ("VN"). */
    private static List<String> displayValues(PDChoice choice) {
        List<String> codes = choice.getOptionsExportValues();
        List<String> shown = choice.getOptionsDisplayValues();
        List<String> result = new ArrayList<>();
        for (String value : choice.getValue()) {
            int index = codes.indexOf(value);
            result.add(index >= 0 && index < shown.size() ? shown.get(index) : value);
        }
        return result;
    }

    private String textUnder(PDPage page, PDRectangle area, float[] quads) throws IOException {
        if (page.getRotation() != 0) {
            return "";
        }
        List<Rectangle2D> regions = new ArrayList<>();
        PDRectangle crop = page.getCropBox();
        if (quads != null && quads.length >= 8) {
            for (int i = 0; i + 7 < quads.length; i += 8) {
                float left = Math.min(Math.min(quads[i], quads[i + 2]), Math.min(quads[i + 4], quads[i + 6]));
                float right = Math.max(Math.max(quads[i], quads[i + 2]), Math.max(quads[i + 4], quads[i + 6]));
                float low = Math.min(Math.min(quads[i + 1], quads[i + 3]), Math.min(quads[i + 5], quads[i + 7]));
                float high = Math.max(Math.max(quads[i + 1], quads[i + 3]), Math.max(quads[i + 5], quads[i + 7]));
                regions.add(region(crop, left, low, right, high));
            }
        } else {
            regions.add(region(crop, area.getLowerLeftX(), area.getLowerLeftY(),
                    area.getUpperRightX(), area.getUpperRightY()));
        }
        PDFTextStripperByArea stripper = new PDFTextStripperByArea();
        stripper.setSortByPosition(true);
        for (int i = 0; i < regions.size(); i++) {
            stripper.addRegion(String.valueOf(i), regions.get(i));
        }
        stripper.extractRegions(page);
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < regions.size(); i++) {
            result.append(stripper.getTextForRegion(String.valueOf(i))).append(' ');
        }
        return clean(result.toString());
    }

    private static Rectangle2D region(PDRectangle crop, float left, float low, float right, float high) {
        return new Rectangle2D.Float(left - crop.getLowerLeftX() - EDGE_TOLERANCE, crop.getUpperRightY() - high,
                right - left, high - low);
    }

    /** One line of text with ligatures spelled out and, under --sanitize, private data masked. */
    private String clean(String text) {
        String result = text.replace("\uFB00", "ff").replace("\uFB01", "fi").replace("\uFB02", "fl")
                .replace("\uFB03", "ffi").replace("\uFB04", "ffl").replace("\u00AD", "")
                .replaceAll("[\\p{Cntrl}\\s\u00A0]+", " ").strip();
        for (SanitizationRule rule : rules) {
            result = rule.getPattern().matcher(result).replaceAll(Matcher.quoteReplacement(rule.getReplacement()));
        }
        return result;
    }

    private static String escape(String text) {
        return text.replaceAll("<(?=[A-Za-z!/?])", "\\\\<");
    }

    /** The page's Markdown with its links in place, followed by whatever could not be placed. */
    String apply(int pageNumber, String markdown) {
        if (pageNumber >= pages.size()) {
            return markdown;
        }
        return apply(pages.get(pageNumber), inline, pageNumber, markdown);
    }

    static String apply(Page page, boolean inline, int pageNumber, String markdown) {
        String body = markdown;
        Set<String> listed = new LinkedHashSet<>();
        for (Link link : page.links) {
            String linked = inline ? placeLink(body, link) : null;
            if (linked != null) {
                body = linked;
            } else if (!isPrinted(link.uri, link.text)) {
                listed.add("- " + target(link.uri, link.text.isEmpty() ? link.uri : link.text));
            }
        }
        if (listed.isEmpty() && page.fields.isEmpty() && page.comments.isEmpty()) {
            return body;
        }
        StringBuilder result = new StringBuilder(body);
        if (!body.isEmpty() && !body.endsWith("\n\n")) {
            result.append(body.endsWith("\n") ? "\n" : "\n\n");
        }
        // The marker lets a reader or a script tell these lists from the page's own text.
        result.append("<!-- PDF annotations: page ").append(pageNumber + 1).append(" -->\n\n");
        appendList(result, "Links", listed);
        appendList(result, "Form fields", page.fields);
        appendList(result, "Comments", page.comments);
        return result.toString();
    }

    private static void appendList(StringBuilder result, String title, Iterable<String> entries) {
        if (entries.iterator().hasNext()) {
            result.append("**").append(title).append("**\n\n");
            entries.forEach(entry -> result.append(entry).append('\n'));
            result.append('\n');
        }
    }

    /** The address already stands in the text, so the link adds nothing ("www.a.org"). */
    private static boolean isPrinted(String uri, String text) {
        return !text.isEmpty() && bare(uri).equals(bare(text));
    }

    private static String bare(String address) {
        return address.replaceAll("\\s+", "").replaceFirst("(?i)^(?:https?://|mailto:)", "")
                .replaceFirst("/$", "").toLowerCase(Locale.ROOT);
    }

    private static String placeLink(String body, Link link) {
        if (link.text.length() < 2 || isPrinted(link.uri, link.text) || !LINK_SCHEME.matcher(link.uri).matches()) {
            return null;
        }
        StringBuilder expression = new StringBuilder("(?<![\\p{L}\\p{N}])");
        String[] words = link.text.split(" ");
        for (int i = 0; i < words.length; i++) {
            boolean last = i == words.length - 1;
            // The Markdown may have closed a word hyphenated at a line end.
            boolean wrapped = !last && words[i].length() > 1 && words[i].endsWith("-");
            expression.append(Pattern.quote(wrapped ? words[i].substring(0, words[i].length() - 1) : words[i]))
                    .append(wrapped ? "-?\\s?" : last ? "" : "\\s+");
        }
        Matcher matcher = Pattern.compile(expression.append("(?![\\p{L}\\p{N}])").toString()).matcher(body);
        int start = -1;
        int end = -1;
        while (matcher.find()) {
            if (start >= 0) {
                return null;
            }
            start = matcher.start();
            end = matcher.end();
        }
        if (start < 0 || body.substring(start, end).contains("\n\n")) {
            return null;
        }
        Matcher taken = PROTECTED.matcher(body);
        while (taken.find()) {
            if (taken.start() < end && taken.end() > start) {
                return null;
            }
        }
        return body.substring(0, start) + target(link.uri, body.substring(start, end)) + body.substring(end);
    }

    private static String target(String uri, String text) {
        String label = escape(text).replace("[", "\\[").replace("]", "\\]");
        if (!LINK_SCHEME.matcher(uri).matches()) {
            // javascript:, file: and the like are reported, never made clickable.
            return (text.equals(uri) ? "" : label + ": ") + "`" + uri.replace("`", "'") + "`";
        }
        String address = uri.replace(" ", "%20").replace("<", "%3C").replace(">", "%3E")
                .replace("|", "%7C").replace("\\", "%5C");
        return "[" + label + "](<" + address + ">)";
    }
}
