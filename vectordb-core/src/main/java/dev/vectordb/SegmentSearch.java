package dev.vectordb;

import dev.vectordb.index.HnswGraph;
import dev.vectordb.index.HnswSearcher;
import dev.vectordb.index.QueryScorer;
import dev.vectordb.storage.Int8Query;
import dev.vectordb.storage.MetadataCodec;
import dev.vectordb.storage.Segment;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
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

  private final HnswOptions hnsw;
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
      HnswGraph graph = v.segment().graph();
      boolean useGraph = graph != null && v.segment().rows() >= hnsw.minRows();
      if (!useGraph || !searchGraph(v, Objects.requireNonNull(graph), graphHits)) {
        scan(v, pool, block);
      }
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
   * Searches a graph segment, without a filter or with the filter strategy. Adds exact-score hits
   * to {@code out}.
   *
   * @return false when the segment must be scanned exactly instead
   */
  private boolean searchGraph(SegmentView v, HnswGraph graph, List<Candidate> out)
      throws IOException {
    Segment seg = v.segment();
    QueryScorer scorer = row -> seg.score(query, queryNormSq, distance, row);
    int ef = hnsw.efSearch();
    if (filter == null) {
      HnswSearcher.Result r = HnswSearcher.search(graph, scorer, v::isLive, k, ef);
      for (int i = 0; i < Math.min(r.size(), k); i++) {
        out.add(Candidate.ofRow(r.scores()[i], v, r.nodes()[i]));
      }
      return true;
    }
    FilteredGraphQuery q =
        new FilteredGraphQuery(v, graph, scorer, k, ef, filter, sampleSelectivity(v, filter));
    try {
      return hnsw.filterStrategy().graphFilter().search(q, out);
    } catch (UncheckedIOException e) {
      throw e.getCause();
    }
  }

  /** Exact scan of one segment into {@code pool}: float32 scores, or int8 scores for rerank. */
  private void scan(SegmentView v, PriorityQueue<Candidate> pool, float[] block)
      throws IOException {
    Segment seg = v.segment();
    Int8Query prepared = int8 && seg.hasCodes() ? seg.prepareInt8(query) : null;
    int rows = seg.rows();
    for (int start = 0; start < rows; start += block.length) {
      int n = Math.min(block.length, rows - start);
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
        if (filter != null && !filter.test(MetadataCodec.decode(seg.metadataBytes(row)))) {
          continue;
        }
        Candidate.offer(pool, poolSize, Candidate.ofRow(s, v, row));
      }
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

  /**
   * Fraction of a sample of live rows that pass {@code filter}. The sample is random with a seed
   * per segment, so it is repeatable; a fixed stride would alias with periodic data (lesson L22).
   */
  private static double sampleSelectivity(SegmentView v, Predicate<Map<String, Object>> filter)
      throws IOException {
    Segment seg = v.segment();
    int live = 0;
    int pass = 0;
    for (int row : sampleRows(seg.rows(), FILTER_SAMPLE_ROWS, seg.id())) {
      if (v.isLive(row)) {
        live++;
        if (filter.test(MetadataCodec.decode(seg.metadataBytes(row)))) {
          pass++;
        }
      }
    }
    return live == 0 ? 0 : (double) pass / live;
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
