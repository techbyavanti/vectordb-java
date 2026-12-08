package dev.vectordb;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The filter selectivity sample (ADR-0004 decision 6). */
class FilterSampleTest {

  /**
   * Regression: a stride of rows / 256 is a multiple of 100 for 640,000 rows, so with data where
   * row % 100 sets a field, every sampled row had the same value. A random sample does not alias.
   */
  @Test
  void sampleDoesNotAliasWithPeriodicRows() {
    int[] sample = DurableCollection.sampleRows(640_000, 256, 7);
    assertEquals(256, sample.length);
    long hits = java.util.Arrays.stream(sample).filter(r -> r % 100 == 0).count();
    assertTrue(hits <= 12, "about 1% of 256 rows, got " + hits);
    long distinctBuckets = java.util.Arrays.stream(sample).map(r -> r % 100).distinct().count();
    assertTrue(distinctBuckets > 80, "many buckets sampled: " + distinctBuckets);
  }

  @Test
  void sampleIsRepeatableAndCoversSmallSegments() {
    assertArrayEquals(
        DurableCollection.sampleRows(50_000, 256, 3), DurableCollection.sampleRows(50_000, 256, 3));
    assertArrayEquals(new int[] {0, 1, 2}, DurableCollection.sampleRows(3, 256, 3));
  }
}
