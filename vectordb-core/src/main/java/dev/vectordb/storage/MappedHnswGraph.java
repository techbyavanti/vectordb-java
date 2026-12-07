package dev.vectordb.storage;

import dev.vectordb.index.HnswGraph;
import java.lang.foreign.MemorySegment;
import java.nio.file.Path;

/**
 * The graph section of a segment file, read in place from the memory map (ADR-0004, decision 3).
 * Level 0 slots are found with one multiplication; upper-level slots with a binary search over the
 * sorted node list of that level.
 *
 * <p>This class is thread-safe for reads.
 */
final class MappedHnswGraph implements HnswGraph {

  private final MemorySegment data;
  private final int size;
  private final int m;
  private final int maxConn0;
  private final int topLevel;
  private final int entryNode;
  private final long[] levelOffsets;
  private final int[] levelCounts;

  private MappedHnswGraph(
      MemorySegment data,
      int size,
      int m,
      int topLevel,
      int entryNode,
      long[] levelOffsets,
      int[] levelCounts) {
    this.data = data;
    this.size = size;
    this.m = m;
    this.maxConn0 = 2 * m;
    this.topLevel = topLevel;
    this.entryNode = entryNode;
    this.levelOffsets = levelOffsets;
    this.levelCounts = levelCounts;
  }

  /**
   * Reads the graph header at {@code offset} and checks that it fits the file.
   *
   * @throws CorruptFileException if a header value is out of range
   */
  static MappedHnswGraph open(Path file, MemorySegment data, long offset, int rows, long end)
      throws CorruptFileException {
    int m = data.get(SegmentFormat.INT, offset);
    int maxConn0 = data.get(SegmentFormat.INT, offset + 4);
    int top = data.get(SegmentFormat.INT, offset + 8);
    int entry = data.get(SegmentFormat.INT, offset + 12);
    if (m < 2 || maxConn0 != 2 * m || top < 0 || top > 64 || entry < 0 || entry >= rows) {
      throw new CorruptFileException(file, "bad graph header");
    }
    long[] offsets = new long[top + 1];
    int[] counts = new int[top + 1];
    for (int level = 0; level <= top; level++) {
      offsets[level] =
          data.get(SegmentFormat.LONG, offset + SegmentFormat.GRAPH_HEADER_BYTES + 8L * level);
      if (offsets[level] < offset || offsets[level] + 4 > end) {
        throw new CorruptFileException(file, "graph level " + level + " offset out of range");
      }
      counts[level] = level == 0 ? rows : data.get(SegmentFormat.INT, offsets[level]);
      long slot = 4L * (1 + (level == 0 ? maxConn0 : m));
      long levelEnd =
          level == 0
              ? offsets[0] + slot * rows
              : offsets[level] + 4 + 4L * counts[level] + slot * counts[level];
      if (counts[level] < 0 || counts[level] > rows || levelEnd > end) {
        throw new CorruptFileException(file, "graph level " + level + " out of range");
      }
    }
    return new MappedHnswGraph(data, rows, m, top, entry, offsets, counts);
  }

  @Override
  public int size() {
    return size;
  }

  @Override
  public int topLevel() {
    return topLevel;
  }

  @Override
  public int entryNode() {
    return entryNode;
  }

  @Override
  public int maxConnections() {
    return m;
  }

  @Override
  public int neighbors(int level, int node, int[] out) {
    long slot;
    if (level == 0) {
      slot = levelOffsets[0] + 4L * (1 + maxConn0) * node;
    } else {
      int index = indexOnLevel(level, node);
      long nodes = levelOffsets[level] + 4;
      slot = nodes + 4L * levelCounts[level] + 4L * (1 + m) * index;
    }
    int n = data.get(SegmentFormat.INT, slot);
    for (int i = 0; i < n; i++) {
      out[i] = data.get(SegmentFormat.INT, slot + 4 + 4L * i);
    }
    return n;
  }

  private int indexOnLevel(int level, int node) {
    long nodes = levelOffsets[level] + 4;
    int lo = 0;
    int hi = levelCounts[level] - 1;
    while (lo <= hi) {
      int mid = (lo + hi) >>> 1;
      int v = data.get(SegmentFormat.INT, nodes + 4L * mid);
      if (v < node) {
        lo = mid + 1;
      } else if (v > node) {
        hi = mid - 1;
      } else {
        return mid;
      }
    }
    throw new IllegalArgumentException("node " + node + " is not on level " + level);
  }
}
