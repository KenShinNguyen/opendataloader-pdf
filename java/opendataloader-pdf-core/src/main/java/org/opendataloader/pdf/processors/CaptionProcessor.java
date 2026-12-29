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

import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.SemanticCaption;
import org.verapdf.wcag.algorithms.entities.SemanticFigure;
import org.verapdf.wcag.algorithms.entities.SemanticTextNode;
import org.verapdf.wcag.algorithms.entities.content.ImageChunk;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.CaptionUtils;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.NodeUtils;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Processor for detecting and linking captions to figures and tables.
 * Identifies text nodes that are likely captions based on proximity and content.
 */
public class CaptionProcessor {

    private static final int MIN_CUT_PROSE_LINES = 3;
    private static final double CAPTION_PROBABILITY = 0.75;

    private static final double CAPTION_VERTICAL_OFFSET_RATIO = 1;
    private static final double CAPTION_HORIZONTAL_OFFSET_RATIO = 1;
    private static final double SUBTLE_IMAGE_RATIO_THRESHOLD = 0.01;

    private static final Pattern FIGURE_LABEL = Pattern.compile("(?iu)^fig(?:ure)?[.]?\\s+\\d");

    // Some producers paint a figure as contiguous horizontal strips. A fresh
    // ImageChunk has no single XObject key, so ImagesUtils renders the union.
    static void mergeFigureTiles(List<IObject> contents) {
        for (int start = 0; start < contents.size(); start++) {
            if (contents.get(start) == null || contents.get(start).getClass() != ImageChunk.class) {
                continue;
            }
            BoundingBox box = new BoundingBox(contents.get(start).getBoundingBox());
            int end = start + 1;
            while (end < contents.size() && contents.get(end) != null && contents.get(end).getClass() == ImageChunk.class) {
                IObject next = contents.get(end);
                if (Math.abs(box.getLeftX() - next.getLeftX()) > 0.25
                        || Math.abs(box.getRightX() - next.getRightX()) > 0.25
                        || Math.abs(box.getBottomY() - next.getTopY()) > 0.25) {
                    break;
                }
                box.union(next.getBoundingBox());
                end++;
            }
            if (end > start + 1 && end < contents.size() && contents.get(end) instanceof SemanticTextNode) {
                SemanticTextNode caption = (SemanticTextNode) contents.get(end);
                if (FIGURE_LABEL.matcher(caption.getValue().trim()).find()
                        && Math.abs(box.getBottomY() - caption.getTopY()) < 3 * caption.getFontSize()) {
                    contents.set(start, new ImageChunk(box));
                    contents.subList(start + 1, end).clear();
                    continue;
                }
            }
            start = end - 1;
        }
    }

    /**
     * Processes content to identify and link captions to images and tables.
     *
     * @param contents the list of content objects to process
     */
    public static void processCaptions(List<IObject> contents) {
        DocumentProcessor.setIndexesForContentsList(contents);
        SemanticFigure imageNode = null;
        SemanticTextNode lastTextNode = null;
        for (IObject content : contents) {
            if (content == null) {
                continue;
            }
            if (content instanceof SemanticTextNode) {
                SemanticTextNode textNode = (SemanticTextNode) content;
                if (textNode.isSpaceNode() || textNode.isEmpty()) {
                    continue;
                }

                if (imageNode != null && isTextNotContainedInImage(imageNode, textNode)) {
                    acceptImageCaption(contents, imageNode, lastTextNode, textNode);
                    imageNode = null;
                }

                lastTextNode = textNode;
            } else if (content instanceof ImageChunk && !isImageSubtle((ImageChunk) content)) {
                if (imageNode != null && isTextNotContainedInImage(imageNode, lastTextNode)) {
                    acceptImageCaption(contents, imageNode, lastTextNode, null);
                    lastTextNode = null;
                }
                imageNode = new SemanticFigure((ImageChunk) content);
                imageNode.setRecognizedStructureId(content.getRecognizedStructureId());
            } else if (content instanceof TableBorder && !((TableBorder) content).isTextBlock()) {
                if (imageNode != null && isTextNotContainedInImage(imageNode, lastTextNode)) {
                    acceptImageCaption(contents, imageNode, lastTextNode, null);
                    lastTextNode = null;
                }
                ImageChunk imageChunk = new ImageChunk(content.getBoundingBox());
                imageChunk.setRecognizedStructureId(content.getRecognizedStructureId());
                imageNode = new SemanticFigure(imageChunk);
                imageNode.setRecognizedStructureId(content.getRecognizedStructureId());
            }
        }
        if (imageNode != null) {
            acceptImageCaption(contents, imageNode, lastTextNode, null);
        }
//        for (IObject content1 : contents) {
//            if (content1 instanceof SemanticTextNode) {
//                SemanticTextNode textNode = (SemanticTextNode)content1;
//                for (IObject content2 : contents) {
//                    if (content2 instanceof ImageChunk) {
//                        SemanticFigure imageNode = new SemanticFigure((ImageChunk) content2);
//                        acceptImageCaption(imageNode, textNode, textNode);
//                    }
//                }
//            }
//        }
    }

    private static boolean isImageSubtle(ImageChunk imageChunk) {
        double imageHeight = imageChunk.getHeight();
        double imageWidth = imageChunk.getWidth();
        if (NodeUtils.areCloseNumbers(imageWidth, 0) || NodeUtils.areCloseNumbers(imageHeight, 0)) {
            return true;
        }
        double aspectRatio = Math.min(imageWidth, imageHeight) / Math.max(imageWidth, imageHeight);
        return aspectRatio < SUBTLE_IMAGE_RATIO_THRESHOLD;
    }


    /**
     * Checks if a text node is not contained within an image's bounding box.
     *
     * @param image the image to check against
     * @param text the text node to check
     * @return true if the text is outside the image bounds, false otherwise
     */
    public static boolean isTextNotContainedInImage(SemanticFigure image, SemanticTextNode text) {
        if (text == null) {
            return true;
        }

        double textSize = text.getFontSize();
        return !image.getBoundingBox().contains(text.getBoundingBox(),
                textSize * CAPTION_HORIZONTAL_OFFSET_RATIO,
                textSize * CAPTION_VERTICAL_OFFSET_RATIO);
    }

    /** A paragraph beside the figure that goes on in the next column or on the next page. */
    static boolean isCutProse(SemanticTextNode node) {
        String value = node.getValue() == null ? "" : node.getValue().trim();
        if (value.isEmpty() || FIGURE_LABEL.matcher(value).find()) {
            return false;
        }
        return node.getLinesNumber() >= MIN_CUT_PROSE_LINES
                && (Character.isLowerCase(value.charAt(value.length() - 1)) || value.endsWith(","))
                // or that began in the last column or on the last page
                || node.getLinesNumber() > 1 && Character.isLowerCase(value.charAt(0));
    }

    private static void acceptImageCaption(List<IObject> contents, SemanticFigure imageNode,
                                           SemanticTextNode previousNode, SemanticTextNode nextNode) {
        if (imageNode.getImages().isEmpty()) {
            return;
        }
        double previousCaptionProbability = CaptionUtils.imageCaptionProbability(previousNode, imageNode);
        double nextCaptionProbability = CaptionUtils.imageCaptionProbability(nextNode, imageNode);
        double captionProbability;
        SemanticTextNode captionNode;
        if (previousCaptionProbability > nextCaptionProbability) {
            captionProbability = previousCaptionProbability;
            captionNode = previousNode;
        } else {
            captionProbability = nextCaptionProbability;
            captionNode = nextNode;
        }
        if (captionProbability >= CAPTION_PROBABILITY && !isCutProse(captionNode)) {
            SemanticCaption semanticCaption = new SemanticCaption(captionNode);
            contents.set(captionNode.getIndex(), semanticCaption);
            semanticCaption.setLinkedContentId(imageNode.getRecognizedStructureId());
        }
    }
}
