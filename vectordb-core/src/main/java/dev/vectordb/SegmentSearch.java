package dev.vectordb;

import dev.vectordb.index.HnswGraph;
import dev.vectordb.index.HnswSearcher;
import dev.vectordb.index.QueryScorer;
import dev.vectordb.storage.Int8Query;
import dev.vectordb.storage.IvfLists;
import dev.vectordb.storage.MetadataCodec;
import dev.vectordb.storage.Segment;
import dev.vectordb.vectorization.VectorKernels;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.SplittableRandom;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/**
 * One vector query over the segments of a snapshot, merged with the memtable hits.
 *
 * <ul>
 *   <li>A segment with a graph of at least {@code minRows} rows is searched with HNSW. With a
 *       filter, the {@link FilterStrategy} decides how (ADR-0004 decision 6).
 *   <li>Any other segment is scanned exactly. With {@link VectorStorage#INT8}, the scan reads int8
 *       codes and keeps the best {@code k * oversample} rows, which are then rescored with float32
 *       (rerank). With oversample 0, the int8 scores are the result (ADR-0005).
 * </ul>
 *
 * <p>Not thread-safe: make one instance for each query. The query vector must already be
 * {@linkplain Metric#prepare prepared}.
 */
final class SegmentSearch {

  /** Rows sampled per segment to estimate the selectivity of a filter. */
  static final int FILTER_SAMPLE_ROWS = 256;

  private static final VectorKernels KERNELS = VectorKernels.best();

  private final HnswOptions hnsw;
  private final IvfOptions ivfOptions;
  private final boolean distance;
  private final boolean int8;
  private final boolean rerank;
  private final int poolSize;
  private final float[] query;
  private final float queryNormSq;
  private final int k;
  private final @Nullable Predicate<Map<String, Object>> filter;
  private final float[] rescored = new float[1];

  SegmentSearch(
      CollectionOptions options,
      Metric metric,
      float[] query,
      float queryNormSq,
      int k,
      @Nullable Predicate<Map<String, Object>> filter) {
    this.hnsw = options.hnsw();
    this.ivfOptions = options.ivf();
    this.distance = metric.isDistance();
    this.int8 = options.storage() == VectorStorage.INT8;
    this.rerank = int8 && options.oversample() > 0;
    this.poolSize = rerank ? (int) Math.min(Integer.MAX_VALUE, (long) k * options.oversample()) : k;
    this.query = query;
    this.queryNormSq = queryNormSq;
    this.k = k;
    this.filter = filter;
  }

  /** The best {@code k} hits of the snapshot's segments and {@code memHits}, best first. */
  List<Hit> search(Snapshot snapshot, List<Hit> memHits) throws IOException {
    // Rows from exact scans; with int8, approximate scores that are reranked below.
    PriorityQueue<Candidate> pool = minHeap();
    // Rows from graphs, with exact float32 scores.
    List<Candidate> graphHits = new ArrayList<>();
    float[] block = new float[VectorCollection.BLOCK_ROWS];
    for (SegmentView v : snapshot.segments()) {
      searchSegment(v, filter == null ? null : SegmentFilter.of(v, filter), graphHits, pool, block);
    }

    PriorityQueue<Candidate> best = minHeap();
    for (Hit h : memHits) {
      Candidate.offer(best, k, Candidate.ofMemtable(h));
    }
    for (Candidate c : graphHits) {
      Candidate.offer(best, k, c);
    }
    for (Candidate c : pool) {
      Candidate.offer(best, k, rerank ? rescore(c) : c);
    }
    return toHits(best);
  }

  /**
   * Searches one segment with the index it has, when it has at least the {@code minRows} of that
   * index: a graph (exact scores into {@code graphHits}), or IVF lists, or else an exact scan.
   */
  private void searchSegment(
      SegmentView v,
      @Nullable SegmentFilter f,
      List<Candidate> graphHits,
      PriorityQueue<Candidate> pool,
      float[] block)
      throws IOException {
    Segment seg = v.segment();
    HnswGraph graph = seg.graph();
    IvfLists lists = seg.ivf();
    if (graph != null && seg.rows() >= hnsw.minRows()) {
      if (!searchGraph(v, graph, f, graphHits)) {
        scan(v, f, pool, block);
      }
    } else if (lists != null && seg.rows() >= ivfOptions.minRows()) {
      searchLists(v, lists, f, pool, block);
    } else {
      scan(v, f, pool, block);
    }
  }

  /**
   * Searches a segment with IVF lists (ADR-0004 decision 9): scans the {@code nprobe} lists whose
   * centroids score best, as row ranges. A filter below the exact-scan limit scans the segment, as
   * for a graph. When the lists read are expected to hold fewer than {@code k} live matching rows,
   * the other lists are read too, so a segment never returns fewer hits than an exact scan.
   */
  private void searchLists(
      SegmentView v,
      IvfLists lists,
      @Nullable SegmentFilter f,
      PriorityQueue<Candidate> pool,
      float[] block)
      throws IOException {
    if (f != null && f.selectivity() < f.exactScanBelow()) {
      scan(v, f, pool, block);
      return;
    }
    Segment seg = v.segment();
    Int8Query prepared = int8 && seg.hasCodes() ? seg.prepareInt8(query) : null;
    float[] scores = new float[lists.lists()];
    lists.scoreCentroids(KERNELS, query, distance, scores);
    int[] best = bestLists(scores, Math.min(ivfOptions.nprobe(), scores.length));
    boolean[] read = new boolean[scores.length];
    long live = 0;
    for (int list : best) {
      read[list] = true;
      scanRange(v, f, lists.start(list), lists.end(list), prepared, pool, block);
      live += v.liveRows(lists.start(list), lists.end(list));
    }
    double expected = live * (f == null ? 1.0 : f.selectivity());
    if (expected < k) {
      for (int list = 0; list < scores.length; list++) {
        if (!read[list]) {
          scanRange(v, f, lists.start(list), lists.end(list), prepared, pool, block);
        }
      }
    }
  }

  /** The indexes of the {@code n} highest scores, best first; ties go to the lower index. */
  static int[] bestLists(float[] scores, int n) {
    PriorityQueue<Integer> heap =
        new PriorityQueue<>(
            n + 1,
            (a, b) -> {
              int c = Float.compare(scores[a], scores[b]);
              return c != 0 ? c : Integer.compare(b, a);
            });
    for (int i = 0; i < scores.length; i++) {
      heap.add(i);
      if (heap.size() > n) {
        heap.poll();
      }
    }
    int[] out = new int[heap.size()];
    for (int i = out.length - 1; i >= 0; i--) {
      out[i] = heap.poll();
    }
    return out;
  }

  /**
   * Searches a graph segment, without a filter or with the filter strategy. Adds exact-score hits
   * to {@code out}.
   *
   * @return false when the segment must be scanned exactly instead
   */
  private boolean searchGraph(
      SegmentView v, HnswGraph graph, @Nullable SegmentFilter f, List<Candidate> out)
      throws IOException {
    Segment seg = v.segment();
    QueryScorer scorer = row -> seg.score(query, queryNormSq, distance, row);
    int ef = hnsw.efSearch();
    if (f == null) {
      HnswSearcher.Result r = HnswSearcher.search(graph, scorer, v::isLive, k, ef);
      for (int i = 0; i < Math.min(r.size(), k); i++) {
        out.add(Candidate.ofRow(r.scores()[i], v, r.nodes()[i]));
      }
      return true;
    }
    FilteredGraphQuery q = new FilteredGraphQuery(v, graph, scorer, k, ef, f);
    try {
      return hnsw.filterStrategy().graphFilter().search(q, out);
    } catch (UncheckedIOException e) {
      throw e.getCause();
    }
  }

  /** Exact scan of one segment into {@code pool}: float32 scores, or int8 scores for rerank. */
  private void scan(
      SegmentView v, @Nullable SegmentFilter f, PriorityQueue<Candidate> pool, float[] block)
      throws IOException {
    Segment seg = v.segment();
    Int8Query prepared = int8 && seg.hasCodes() ? seg.prepareInt8(query) : null;
    scanRange(v, f, 0, seg.rows(), prepared, pool, block);
  }

  /**
   * Exact scan of the rows from {@code from} (inclusive) to {@code to} (exclusive) into {@code
   * pool}: float32 scores, or int8 scores for rerank when {@code prepared} is not null. With a
   * filter that the metadata index answers, only the index rows are scored: measured, this is
   * faster than the block scan up to 50% selectivity and equal at 90% (`metadata-index.md`).
   */
  private void scanRange(
      SegmentView v,
      @Nullable SegmentFilter f,
      int from,
      int to,
      @Nullable Int8Query prepared,
      PriorityQueue<Candidate> pool,
      float[] block)
      throws IOException {
    Segment seg = v.segment();
    BitSet candidates = f == null ? null : f.candidates();
    if (f != null && candidates != null) {
      scanRows(v, f, candidates, from, to, prepared, pool, block);
      return;
    }
    for (int start = from; start < to; start += block.length) {
      int n = Math.min(block.length, to - start);
      if (prepared != null) {
        seg.scoreRowsInt8(prepared, queryNormSq, distance, start, n, block);
      } else {
        seg.scoreRows(query, queryNormSq, distance, start, n, block);
      }
      for (int i = 0; i < n; i++) {
        int row = start + i;
        float s = block[i];
        if (!v.isLive(row) || (pool.size() == poolSize && s <= pool.peek().score())) {
          continue;
        }
        if (f != null && !matches(f, row)) {
          continue;
        }
        Candidate.offer(pool, poolSize, Candidate.ofRow(s, v, row));
      }
    }
  }

  /**
   * Scores only the live rows in {@code rows} that pass the filter, from {@code from} to {@code
   * to}.
   */
  private void scanRows(
      SegmentView v,
      SegmentFilter f,
      BitSet rows,
      int from,
      int to,
      @Nullable Int8Query prepared,
      PriorityQueue<Candidate> pool,
      float[] block)
      throws IOException {
    Segment seg = v.segment();
    for (int row = rows.nextSetBit(from); row >= 0 && row < to; row = rows.nextSetBit(row + 1)) {
      if (!v.isLive(row) || !matches(f, row)) {
        continue;
      }
      if (prepared != null) {
        seg.scoreRowsInt8(prepared, queryNormSq, distance, row, 1, block);
      } else {
        seg.scoreRows(query, queryNormSq, distance, row, 1, block);
      }
      float s = block[0];
      if (pool.size() < poolSize || s > pool.peek().score()) {
        Candidate.offer(pool, poolSize, Candidate.ofRow(s, v, row));
      }
    }
  }

  private static boolean matches(SegmentFilter f, int row) throws IOException {
    try {
      return f.matches(row);
    } catch (UncheckedIOException e) {
      throw e.getCause();
    }
  }

  /** The candidate with its float32 score, when its segment has int8 codes. */
  private Candidate rescore(Candidate c) {
    SegmentView v = Objects.requireNonNull(c.segment());
    if (!v.segment().hasCodes()) {
      return c;
    }
    v.segment().scoreRows(query, queryNormSq, distance, c.row(), 1, rescored);
    return Candidate.ofRow(rescored[0], v, c.row());
  }

  private static List<Hit> toHits(PriorityQueue<Candidate> heap) throws IOException {
    List<Candidate> best = new ArrayList<>(heap);
    best.sort(Comparator.comparingDouble(Candidate::score).reversed());
    List<Hit> hits = new ArrayList<>(best.size());
    for (Candidate c : best) {
      Hit memHit = c.memHit();
      if (memHit != null) {
        hits.add(memHit);
      } else {
        Segment s = Objects.requireNonNull(c.segment()).segment();
        hits.add(
            new Hit(
                s.recordId(c.row()), c.score(), MetadataCodec.decode(s.metadataBytes(c.row()))));
      }
    }
    return hits;
  }

  private static PriorityQueue<Candidate> minHeap() {
    return new PriorityQueue<>(Comparator.comparingDouble(Candidate::score));
  }

  /** {@code n} rows drawn uniformly (with replacement) from {@code rows}, or all when fewer. */
  static int[] sampleRows(int rows, int n, long seed) {
    if (rows <= n) {
      int[] all = new int[rows];
      Arrays.setAll(all, i -> i);
      return all;
    }
    return new SplittableRandom(seed).ints(n, 0, rows).toArray();
  }
}
