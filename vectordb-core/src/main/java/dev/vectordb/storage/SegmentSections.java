package dev.vectordb.storage;

import dev.vectordb.index.OnHeapHnswGraph;
import org.jspecify.annotations.Nullable;

/**
 * The optional sections of a segment file ({@link SegmentFormat}).
 *
 * @param int8 true to write int8 codes of the rows (ADR-0005)
 * @param graph an HNSW graph over the rows, or null (ADR-0004)
 * @param ivf IVF lists over the rows, which are in list order, or null (ADR-0004 decision 9)
 * @param pq product-quantization codes of the rows, or null (ADR-0005 decision 8)
 */
public record SegmentSections(
    boolean int8, @Nullable OnHeapHnswGraph graph, @Nullable IvfLists ivf, @Nullable PqCodes pq) {}
