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
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;

import java.util.ArrayList;
import java.util.List;
import java.util.SortedSet;

/**
 * Borderless tables found from text alignment alone: runs of lines made of short,
 * column-aligned cells (see {@link RuledTableProcessor#detectAlignedGrids}). Runs after
 * the other table processors. A table they found wins, with its fuller header, unless
 * it has fewer columns than the grid over the same rows (then it merged columns the
 * alignment keeps apart) or as many columns but fewer rows (then it stopped at a row
 * with an empty cell): the grid replaces it.
 */
public class AlignedGridTableProcessor extends AbstractTableProcessor {

    private static final double MIN_OVERLAP = 0.01;

    @Override
    public void processTables(List<List<IObject>> contents) {
        for (int pageNumber : getPagesWithPossibleTables(contents)) {
            SortedSet<TableBorder> existing = StaticContainers.getTableBordersCollection().getTableBorders(pageNumber);
            List<TableBorder> grids = RuledTableProcessor.detectAlignedGrids(contents.get(pageNumber), new ArrayList<>());
            for (TableBorder grid : grids) {
                List<TableBorder> overlapping = new ArrayList<>();
                for (TableBorder table : existing) {
                    if (table.getBoundingBox().getIntersectionPercent(grid.getBoundingBox()) > MIN_OVERLAP
                        || grid.getBoundingBox().getIntersectionPercent(table.getBoundingBox()) > MIN_OVERLAP) {
                        overlapping.add(table);
                    }
                }
                int rows = 0;
                for (TableBorder table : overlapping) {
                    rows += table.getNumberOfRows();
                }
                boolean replaces = true;
                for (TableBorder table : overlapping) {
                    replaces &= !table.isTextBlock() && (table.getNumberOfColumns() < grid.getNumberOfColumns()
                        || (table.getNumberOfColumns() == grid.getNumberOfColumns()
                            && rows < grid.getNumberOfRows() && coversRows(grid, table)));
                }
                if (replaces) {
                    existing.removeAll(overlapping);
                    existing.add(grid);
                }
            }
        }
    }

    /** Whether the grid holds every row of the table: it then only adds the rows the table missed. */
    private static boolean coversRows(TableBorder grid, TableBorder table) {
        double rowHeight = (table.getTopY() - table.getBottomY()) / table.getNumberOfRows();
        return grid.getTopY() >= table.getTopY() - rowHeight / 2 && grid.getBottomY() <= table.getBottomY() + rowHeight / 2;
    }

    @Override
    protected List<List<TableBorder>> getTables(List<List<IObject>> contents, List<Integer> pageNumbers) {
        List<List<TableBorder>> tables = new ArrayList<>();
        for (int pageNumber : pageNumbers) {
            tables.add(RuledTableProcessor.detectAlignedGrids(contents.get(pageNumber), new ArrayList<>()));
        }
        return tables;
    }
}
