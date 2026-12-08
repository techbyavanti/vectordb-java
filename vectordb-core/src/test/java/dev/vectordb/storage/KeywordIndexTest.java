package dev.vectordb.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The keyword index (ADR-0006): BM25 scores, and the index kept in step with the records. */
class KeywordIndexTest {

  @TempDir Path dir;

  private long seq = 1;

  private void put(RecordStore s, String id, @Nullable String text) throws IOException {
    s.apply(seq++, List.of(new WalOperation.Upsert(id, new float[] {1f}, Map.of(), text)));
  }

  private static List<String> ids(List<KeywordReader.KeywordHit> hits) {
    return hits.stream().map(KeywordReader.KeywordHit::id).toList();
  }

  /** FTS5 bm25(): idf = ln((N - n + 0.5) / (n + 0.5)), at least 1e-6; k1 = 1.2; b = 0.75. */
  private static double bm25(int n, int docs, double freq, double len, double avgdl) {
    double idf = Math.log((docs - n + 0.5) / (n + 0.5));
    if (idf <= 0) {
      idf = 1e-6;
    }
    return idf * (freq * 2.2) / (freq + 1.2 * (1 - 0.75 + 0.75 * len / avgdl));
  }

  /**
   * Plan acceptance: BM25 scores match a hand-computed reference. Without term pruning, so that the
   * exact FTS5 formula is checked. Corpus of 5 records, 12 tokens, avgdl 2.4. "apple" is in 2
   * records; "banana" in 3 (more than half, so its idf is 1e-6, as in FTS5); "cherry" in 2.
   */
  @Test
  void scoresMatchAHandComputedReference() throws IOException {
    try (RecordStore s = RecordStore.open(dir.resolve("c.db"));
        KeywordReader r = KeywordReader.open(dir.resolve("c.db"), 1)) {
      put(s, "a", "apple banana apple"); // 3 tokens
      put(s, "b", "banana cherry"); // 2
      put(s, "c", "cherry date elderberry fig"); // 4
      put(s, "d", "grape"); // 1
      put(s, "e", "apple banana"); // 2
      double avgdl = 12 / 5.0;

      List<KeywordReader.KeywordHit> apple = r.keyword("apple", 10, m -> true, TermPruning.NONE);
      assertEquals(List.of("a", "e"), ids(apple));
      assertEquals(bm25(2, 5, 2, 3, avgdl), apple.get(0).score(), 1e-9);
      assertEquals(bm25(2, 5, 1, 2, avgdl), apple.get(1).score(), 1e-9);

      // OR of two terms: a record scores the sum over the terms it contains.
      List<KeywordReader.KeywordHit> two =
          r.keyword("Banana, cherry!", 10, m -> true, TermPruning.NONE);
      double b = bm25(3, 5, 1, 2, avgdl) + bm25(2, 5, 1, 2, avgdl);
      double c = bm25(2, 5, 1, 4, avgdl);
      assertEquals(List.of("b", "c", "e", "a"), ids(two));
      assertEquals(b, two.get(0).score(), 1e-9);
      assertEquals(c, two.get(1).score(), 1e-9);
      assertEquals(bm25(3, 5, 1, 2, avgdl), two.get(2).score(), 1e-9, "banana alone: idf 1e-6");
      s.checkKeywordIndex();
    }
  }

  @Test
  void indexFollowsUpdatesDeletesAndFlushPurge() throws IOException {
    try (RecordStore s = RecordStore.open(dir.resolve("c.db"));
        KeywordReader r = KeywordReader.open(dir.resolve("c.db"), 1)) {
      put(s, "a", "red apple");
      put(s, "b", "green apple");
      put(s, "c", "café au lait");
      assertEquals(List.of("c"), ids(r.keyword("CAFE", 10, m -> true)), "case and accents fold");

      put(s, "a", "yellow banana"); // replaces the text
      assertEquals(List.of("b"), ids(r.keyword("apple", 10, m -> true)));
      assertEquals(List.of("a"), ids(r.keyword("banana", 10, m -> true)));

      put(s, "b", null); // an upsert without text leaves the index
      assertTrue(r.keyword("apple", 10, m -> true).isEmpty());

      s.apply(seq++, List.of(new WalOperation.Delete("a")));
      assertTrue(r.keyword("banana", 10, m -> true).isEmpty(), "a delete leaves the index");
      s.apply(1, List.of(new WalOperation.Upsert("a", new float[] {1f}, Map.of(), "old")));
      assertTrue(r.keyword("old", 10, m -> true).isEmpty(), "an older version changes nothing");
      s.checkKeywordIndex();

      // A flush commit purges deleted rows; the index stays consistent.
      s.commit(new Manifest.Commit(List.of(), List.of(), List.of(), List.of(), seq));
      s.checkKeywordIndex();
      assertEquals(List.of("c"), ids(r.keyword("lait", 10, m -> true)));
    }
  }

  /** A version-1 database (no keyword index) gets the index and its rows when it opens. */
  @Test
  void migrationIndexesExistingText() throws Exception {
    Path db = dir.resolve("c.db");
    try (RecordStore s = RecordStore.open(db)) {
      put(s, "a", "old text");
      put(s, "b", null);
    }
    try (java.sql.Connection c = java.sql.DriverManager.getConnection("jdbc:sqlite:" + db);
        java.sql.Statement st = c.createStatement()) {
      for (String t : List.of("insert", "update", "delete")) {
        st.execute("DROP TRIGGER records_fts_" + t);
      }
      st.execute("DROP TABLE records_fts_vocab");
      st.execute("DROP TABLE records_fts");
      st.execute("PRAGMA user_version = 1");
    }
    try (RecordStore s = RecordStore.open(db);
        KeywordReader r = KeywordReader.open(db, 1)) {
      assertEquals(Integer.toString(RecordStore.SCHEMA_VERSION), s.pragma("user_version"));
      assertEquals(List.of("a"), ids(r.keyword("text", 10, m -> true)));
      s.checkKeywordIndex();
    }
  }

  @Test
  void userTextIsNeverAnFts5SyntaxError() throws IOException {
    try (RecordStore s = RecordStore.open(dir.resolve("c.db"));
        KeywordReader r = KeywordReader.open(dir.resolve("c.db"), 1)) {
      put(s, "a", "C++ and AND NEAR");
      assertEquals(List.of("a"), ids(r.keyword("C++ AND (\"near* -", 10, m -> true)));
      assertTrue(r.keyword("  ++ -- ", 10, m -> true).isEmpty(), "no term: no result");
      assertTrue(r.keyword("", 10, m -> true).isEmpty());
    }
  }

  @Test
  void acceptStopsAfterKAcceptedMatches() throws IOException {
    try (RecordStore s = RecordStore.open(dir.resolve("c.db"));
        KeywordReader r = KeywordReader.open(dir.resolve("c.db"), 1)) {
      for (int i = 0; i < 20; i++) {
        s.apply(
            seq++,
            List.of(
                new WalOperation.Upsert(
                    "id-" + i,
                    new float[] {1f},
                    Map.of("even", i % 2 == 0),
                    "word " + "x ".repeat(i))));
      }
      List<KeywordReader.KeywordHit> hits =
          r.keyword("word", 3, m -> Boolean.TRUE.equals(MetadataCodec.decode(m).get("even")));
      assertEquals(List.of("id-0", "id-2", "id-4"), ids(hits), "shorter text ranks higher");
    }
  }

  /**
   * Term pruning (ADR-0006): a term in at least half of the records is left out when another term
   * stays. The ranks of the remaining matches stay; only records that match common terms alone drop
   * out. A query of common terms only keeps all its terms.
   */
  @Test
  void commonTermsAreLeftOutWhenARareTermStays() throws IOException {
    Path db = dir.resolve("c.db");
    try (RecordStore s = RecordStore.open(db);
        KeywordReader r = KeywordReader.open(db, 1)) {
      put(s, "a", "the cat");
      put(s, "b", "the dog");
      put(s, "c", "the bird");
      put(s, "d", "a fish");
      List<String> all = ids(r.keyword("the Dog", 10, m -> true, TermPruning.NONE));
      List<String> pruned = ids(r.keyword("the Dog", 10, m -> true));
      assertEquals(List.of("b", "a", "c"), all, "'the' is in 3 of 4 records");
      assertEquals(List.of("b"), pruned, "'the' is left out; 'dog' stays");
      assertEquals(List.of("a", "b", "c"), ids(r.keyword("the", 10, m -> true)), "only common");

      put(s, "e", "dog"); // a commit: the cached counts are read again
      put(s, "f", "dog");
      put(s, "g", "dog");
      // Now 'dog' is in 4 of 7 records (common) and 'the' in 3 of 7 (not common any more).
      assertEquals(
          Set.of("a", "b", "c"),
          Set.copyOf(ids(r.keyword("the dog", 10, m -> true))),
          "the counts were read again after the commit, so 'dog' is left out now");
    }
  }
}
