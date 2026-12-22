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

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.contentstream.operator.OperatorName;
import org.apache.pdfbox.contentstream.operator.OperatorProcessor;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType3Font;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;
import org.apache.pdfbox.pdmodel.graphics.form.PDTransparencyGroup;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.util.Matrix;
import org.apache.pdfbox.util.Vector;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;

import java.awt.geom.GeneralPath;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Drops text that a clipping path keeps off the page. Artwork placed in a page layout
 * often carries a whole sheet of drawings and shows only one of them: the labels of the
 * others are in the content stream, but no reader ever sees them.
 *
 * <p>Only the bounds of each clipping path are used, so a run is dropped only when it
 * lies entirely outside a rectangle around the visible area.
 */
final class ClippedTextFilter extends PDFGraphicsStreamEngine {
    private static final Logger LOGGER = Logger.getLogger(ClippedTextFilter.class.getName());

    /** One text-showing operation. */
    private static final class Run {
        final StringBuilder text = new StringBuilder();
        Rectangle2D bounds;
        boolean visible;
    }

    private final GeneralPath path = new GeneralPath();
    private final Deque<Rectangle2D> saved = new ArrayDeque<>();
    private Rectangle2D clip;
    /** Fonts are slow to load, so the first look at a page goes without them. */
    private final boolean withFonts;
    private boolean suspicious;
    private final List<Run> runs = new ArrayList<>();
    private Run run;

    private ClippedTextFilter(PDPage page, boolean withFonts) {
        super(page);
        this.withFonts = withFonts;
        ignore(OperatorName.SHADING_FILL);
        ignore(OperatorName.BEGIN_INLINE_IMAGE);
        if (!withFonts) {
            ignore(OperatorName.SET_FONT_AND_SIZE);
            ignore(OperatorName.SET_GRAPHICS_STATE_PARAMS);
        }
    }

    private void ignore(String operator) {
        addOperator(new OperatorProcessor(this) {
            @Override
            public void process(Operator ignored, List<COSBase> operands) {
                // Has no effect on where text is or whether it is clipped.
            }

            @Override
            public String getName() {
                return operator;
            }
        });
    }

    /**
     * Returns the contents of each page without its clipped text.
     *
     * @param selected the zero-based pages to look at, or null for all of them
     */
    static void filter(String file, String password, List<?>[] pages, Set<Integer> selected) {
        try (PDDocument pdf = Loader.loadPDF(new File(file), password == null ? "" : password)) {
            for (int i = 0; i < Math.min(pages.length, pdf.getNumberOfPages()); i++) {
                if (selected != null && !selected.contains(i) || pages[i] == null) {
                    continue;
                }
                try {
                    pages[i] = filterPage(pdf.getPage(i), pages[i]);
                } catch (IOException | RuntimeException ex) {
                    LOGGER.log(Level.FINE, "Could not read the clipping paths of page " + (i + 1), ex);
                }
            }
        } catch (IOException | RuntimeException ex) {
            LOGGER.log(Level.FINE, "Could not read clipping paths", ex);
        }
    }

    private static List<?> filterPage(PDPage page, List<?> contents) throws IOException {
        ClippedTextFilter outline = new ClippedTextFilter(page, false);
        outline.processPage(page);
        if (!outline.suspicious) {
            return contents;
        }
        ClippedTextFilter reader = new ClippedTextFilter(page, true);
        reader.processPage(page);
        return withoutHidden(contents, reader.runs);
    }

    private static List<?> withoutHidden(List<?> contents, List<Run> runs) {
        // The same artwork can be drawn several times in one place under different clips.
        // Its copies are identical, so only their number matters.
        Map<List<Object>, List<TextChunk>> copies = new HashMap<>();
        for (Object item : contents) {
            if (item instanceof TextChunk && !squeeze(((TextChunk) item).getValue()).isEmpty()) {
                BoundingBox box = ((TextChunk) item).getBoundingBox();
                copies.computeIfAbsent(Arrays.asList(squeeze(((TextChunk) item).getValue()),
                        Math.round(box.getLeftX()), Math.round(box.getBottomY())),
                        ignored -> new ArrayList<>()).add((TextChunk) item);
            }
        }
        Set<Object> dropped = Collections.newSetFromMap(new IdentityHashMap<>());
        for (List<TextChunk> same : copies.values()) {
            String value = squeeze(same.get(0).getValue());
            BoundingBox box = same.get(0).getBoundingBox();
            int visible = 0;
            int hidden = 0;
            for (Run run : runs) {
                if (run.bounds.contains(box.getCenterX(), box.getCenterY())
                        && run.bounds.contains(box.getLeftX() + 0.2, box.getBottomY() + 0.2)
                        && run.text.indexOf(value) >= 0) {
                    if (run.visible) {
                        visible++;
                    } else {
                        hidden++;
                    }
                }
            }
            if (hidden > 0) {
                dropped.addAll(same.subList(Math.min(visible, same.size()), same.size()));
            }
        }
        if (dropped.isEmpty()) {
            return contents;
        }
        List<Object> result = new ArrayList<>(contents);
        result.removeIf(dropped::contains);
        return result;
    }

    private static String squeeze(String text) {
        return text == null ? "" : text.replaceAll("[\\s\\u00a0\\u0000]+", "");
    }

    @Override
    public void saveGraphicsState() {
        super.saveGraphicsState();
        saved.push(clip == null ? new Rectangle2D.Double(0, 0, -1, -1) : clip);
    }

    @Override
    public void restoreGraphicsState() {
        super.restoreGraphicsState();
        if (!saved.isEmpty()) {
            clip = saved.pop();
            if (clip.getWidth() < 0) {
                clip = null;
            }
        }
    }

    // A form restores the state of its caller even when its own q and Q are unbalanced.
    @Override
    public void showForm(PDFormXObject form) throws IOException {
        Rectangle2D before = clip;
        Deque<Rectangle2D> stack = new ArrayDeque<>(saved);
        super.showForm(form);
        clip = before;
        saved.clear();
        saved.addAll(stack);
    }

    @Override
    public void showTransparencyGroup(PDTransparencyGroup form) throws IOException {
        Rectangle2D before = clip;
        Deque<Rectangle2D> stack = new ArrayDeque<>(saved);
        super.showTransparencyGroup(form);
        clip = before;
        saved.clear();
        saved.addAll(stack);
    }

    @Override
    public void clip(int windingRule) {
        Rectangle2D bounds = path.getBounds2D();
        if (path.getCurrentPoint() == null || bounds.isEmpty()) {
            return;
        }
        if (clip == null) {
            clip = bounds;
        } else if (clip.intersects(bounds)) {
            clip = clip.createIntersection(bounds);
        } else {
            clip = new Rectangle2D.Double(-1e6, -1e6, 0.01, 0.01); // Nothing is visible.
        }
    }

    @Override
    public void showTextString(byte[] string) throws IOException {
        if (begin()) {
            super.showTextString(string);
            end();
        }
    }

    @Override
    public void showTextStrings(COSArray array) throws IOException {
        if (begin()) {
            super.showTextStrings(array);
            end();
        }
    }

    private boolean begin() {
        if (withFonts) {
            run = new Run();
            return true;
        }
        if (clip != null && getTextMatrix() != null) {
            Matrix origin = getTextMatrix().multiply(getGraphicsState().getCurrentTransformationMatrix());
            suspicious |= !clip.contains(origin.getTranslateX(), origin.getTranslateY());
        }
        return false;
    }

    private void end() {
        if (run.bounds != null) {
            runs.add(run);
        }
        run = null;
    }

    @Override
    protected void showGlyph(Matrix matrix, PDFont font, int code, Vector advance) {
        String text = squeeze(font.toUnicode(code));
        if (run == null || text.isEmpty()) {
            return;
        }
        run.text.append(text);
        GeneralPath box = new GeneralPath();
        float width = Math.max(advance.getX(), 0.1f);
        Point2D corner = matrix.transformPoint(0, -0.3f);
        box.moveTo(corner.getX(), corner.getY());
        for (Point2D next : List.of(matrix.transformPoint(width, -0.3f), matrix.transformPoint(width, 1),
                matrix.transformPoint(0, 1))) {
            box.lineTo(next.getX(), next.getY());
        }
        Rectangle2D bounds = box.getBounds2D();
        run.visible |= clip == null || clip.intersects(bounds);
        run.bounds = run.bounds == null ? bounds : run.bounds.createUnion(bounds);
    }

    @Override
    protected void showType3Glyph(Matrix matrix, PDType3Font font, int code, Vector advance) {
        // Reached only through showGlyph, which never draws.
    }

    @Override
    public void appendRectangle(Point2D p0, Point2D p1, Point2D p2, Point2D p3) {
        path.moveTo(p0.getX(), p0.getY());
        path.lineTo(p1.getX(), p1.getY());
        path.lineTo(p2.getX(), p2.getY());
        path.lineTo(p3.getX(), p3.getY());
        path.closePath();
    }

    @Override
    public void moveTo(float x, float y) {
        path.moveTo(x, y);
    }

    @Override
    public void lineTo(float x, float y) {
        if (path.getCurrentPoint() == null) {
            path.moveTo(x, y);
        } else {
            path.lineTo(x, y);
        }
    }

    @Override
    public void curveTo(float x1, float y1, float x2, float y2, float x3, float y3) {
        if (path.getCurrentPoint() == null) {
            path.moveTo(x3, y3);
        } else {
            path.curveTo(x1, y1, x2, y2, x3, y3);
        }
    }

    @Override
    public Point2D getCurrentPoint() {
        return path.getCurrentPoint();
    }

    @Override
    public void closePath() {
        if (path.getCurrentPoint() != null) {
            path.closePath();
        }
    }

    @Override
    public void endPath() {
        path.reset();
    }

    @Override
    public void strokePath() {
        path.reset();
    }

    @Override
    public void fillPath(int windingRule) {
        path.reset();
    }

    @Override
    public void fillAndStrokePath(int windingRule) {
        path.reset();
    }

    @Override
    public void drawImage(PDImage image) {
        // Not text.
    }

    @Override
    public void shadingFill(COSName name) {
        // Not text.
    }
}
