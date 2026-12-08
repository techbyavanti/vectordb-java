package dev.vectordb.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.vectordb.storage.Manifest.Commit;
import dev.vectordb.storage.Manifest.DeleteGeneration;
import dev.vectordb.storage.Manifest.RecordLocation;
import dev.vectordb.storage.Manifest.SegmentEntry;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ManifestTest {

  @TempDir Path dir;

  private Path db() {
    return dir.resolve("collection.db");
  }

  private static WalOperation.Upsert up(String id) {
    return new WalOperation.Upsert(id, new float[] {1f}, Map.of(), null);
  }

  private static Commit flush(long segment, int rows, long flushedSeq, RecordLocation... locs) {
    return new Commit(
        List.of(new SegmentEntry(segment, rows, 0, 0)),
        List.of(),
        List.of(),
        List.of(locs),
        flushedSeq);
  }

  private static RecordStore.Location location(RecordStore s, String id) throws IOException {
    RecordStore.Location l = s.get(id).orElseThrow().location();
    return java.util.Objects.requireNonNull(l, id);
  }

  @Test
  void newCollectionHasAnEmptyManifest() throws IOException {
    try (RecordStore s = RecordStore.open(db())) {
      assertEquals(new Manifest(0, 0, 1, List.of()), s.readManifest());
    }
  }

  @Test
  void flushCommitSetsSegmentsLocationsAndSequence() throws IOException {
    try (RecordStore s = RecordStore.open(db())) {
      s.apply(1, List.of(up("a"), up("b")));
      Manifest m =
          s.commit(
              flush(1, 2, 2, new RecordLocation("a", 1, 1, 0), new RecordLocation("b", 2, 1, 1)));
      assertEquals(new Manifest(1, 2, 2, List.of(new SegmentEntry(1, 2, 0, 0))), m);
      assertEquals(new RecordStore.Location(1, 1), location(s, "b"));
    }
    try (RecordStore s = RecordStore.open(db())) {
      assertEquals(1, s.readManifest().generation(), "the commit survives a reopen");
      assertEquals(new RecordStore.Location(1, 0), location(s, "a"));
    }
  }

  /** A newer upsert that arrives while a flush runs keeps its memtable state (no location). */
  @Test
  void locationAppliesOnlyToTheFlushedVersion() throws IOException {
    try (RecordStore s = RecordStore.open(db())) {
      s.apply(1, List.of(up("a")));
      s.apply(2, List.of(up("a")));
      s.commit(flush(1, 1, 1, new RecordLocation("a", 1, 1, 0)));
      assertNull(s.get("a").orElseThrow().location());
      assertEquals(2, s.get("a").orElseThrow().sequence());
      // The flushed row now holds an old version: a pending tombstone for the next flush.
      assertEquals(Optional.of(new RecordStore.Location(1, 0)), s.staleRow("a"));
      assertEquals(List.of(new RecordStore.Location(1, 0)), s.staleRows());
    }
  }

  /**
   * A delete keeps a marked row, with the location of the flushed version, until the flush that
   * commits its tombstone. Then the row goes.
   */
  @Test
  void deletedIdKeepsItsStaleRowUntilTheTombstoneCommits() throws IOException {
    try (RecordStore s = RecordStore.open(db())) {
      s.apply(1, List.of(up("a"), up("b")));
      s.commit(flush(1, 2, 2, new RecordLocation("a", 1, 1, 0), new RecordLocation("b", 2, 1, 1)));
      s.apply(3, List.of(new WalOperation.Delete("a")));
      assertTrue(s.get("a").isEmpty());
      assertEquals(1, s.count());
      assertEquals(Optional.of(new RecordStore.Location(1, 0)), s.staleRow("a"));

      s.commit(
          new Commit(List.of(), List.of(), List.of(new DeleteGeneration(1, 1, 1)), List.of(), 3));
      assertEquals(List.of(), s.staleRows());
      s.apply(4, List.of(up("a")));
      assertEquals(Optional.empty(), s.staleRow("a"), "the new version is not flushed yet");
    }
  }

  @Test
  void deleteGenerationsOnlyMoveForward() throws IOException {
    try (RecordStore s = RecordStore.open(db())) {
      s.commit(flush(1, 10, 0));
      Commit gen1 =
          new Commit(List.of(), List.of(), List.of(new DeleteGeneration(1, 1, 3)), List.of(), 0);
      s.commit(gen1);
      assertThrows(IllegalArgumentException.class, () -> s.commit(gen1));
      Manifest m =
          s.commit(
              new Commit(
                  List.of(), List.of(), List.of(new DeleteGeneration(1, 2, 4)), List.of(), 0));
      assertEquals(new SegmentEntry(1, 10, 2, 4), m.segment(1).orElseThrow());
      assertEquals(Set.of("seg_1.seg", "seg_1.del_2"), m.fileNames());
      assertThrows(
          IllegalArgumentException.class,
          () ->
              s.commit(
                  new Commit(
                      List.of(), List.of(), List.of(new DeleteGeneration(1, 3, 11)), List.of(), 0)),
          "more deleted rows than rows");
    }
  }

  @Test
  void compactionReplacesSegmentsAndMovesLocations() throws IOException {
    try (RecordStore s = RecordStore.open(db())) {
      s.apply(1, List.of(up("a")));
      s.commit(flush(1, 1, 1, new RecordLocation("a", 1, 1, 0)));
      s.apply(2, List.of(up("b")));
      s.commit(flush(2, 1, 2, new RecordLocation("b", 2, 2, 0)));
      Manifest m =
          s.commit(
              new Commit(
                  List.of(new SegmentEntry(3, 2, 0, 0)),
                  List.of(1L, 2L),
                  List.of(),
                  List.of(new RecordLocation("a", 1, 3, 0), new RecordLocation("b", 2, 3, 1)),
                  0));
      assertEquals(new Manifest(3, 2, 4, List.of(new SegmentEntry(3, 2, 0, 0))), m);
      assertEquals(new RecordStore.Location(3, 1), location(s, "b"));
    }
  }

  /** A failed commit changes nothing: not the segments, not the locations, not the generation. */
  @Test
  void removingASegmentThatRecordsStillUseIsRefused() throws IOException {
    try (RecordStore s = RecordStore.open(db())) {
      s.apply(1, List.of(up("a")));
      Manifest before = s.commit(flush(1, 1, 1, new RecordLocation("a", 1, 1, 0)));
      Commit lossy =
          new Commit(List.of(new SegmentEntry(2, 0, 0, 0)), List.of(1L), List.of(), List.of(), 0);
      assertThrows(IllegalStateException.class, () -> s.commit(lossy));
      assertEquals(before, s.readManifest());
      assertEquals(new RecordStore.Location(1, 0), location(s, "a"));
    }
  }

  @Test
  void invalidCommitsAreRefusedAndChangeNothing() throws IOException {
    try (RecordStore s = RecordStore.open(db())) {
      s.apply(1, List.of(up("a")));
      Manifest before = s.commit(flush(1, 1, 1, new RecordLocation("a", 1, 1, 0)));
      List<Commit> bad =
          List.of(
              flush(1, 1, 1), // segment ID already used
              new Commit(List.of(), List.of(7L), List.of(), List.of(), 0), // not live
              new Commit(
                  List.of(), List.of(), List.of(new DeleteGeneration(9, 1, 0)), List.of(), 0),
              flush(2, 1, 1, new RecordLocation("a", 1, 5, 0))); // location in no live segment
      for (Commit c : bad) {
        assertThrows(IllegalArgumentException.class, () -> s.commit(c), c.toString());
        assertEquals(before, s.readManifest());
      }
    }
  }

  @Test
  void aLiveSegmentIdCannotBeAddedAgainAndTheNextIdOnlyGrows() throws IOException {
    try (RecordStore s = RecordStore.open(db())) {
      s.commit(flush(1, 0, 0));
      assertThrows(IllegalArgumentException.class, () -> s.commit(flush(1, 0, 0)), "1 is live");
      s.commit(flush(3, 0, 0));
      // A background merge reserved ID 2 before the flush of 3; it commits later (ADR-0001).
      s.commit(
          new Commit(List.of(new SegmentEntry(2, 1, 0, 0)), List.of(1L), List.of(), List.of(), 0));
      assertEquals(4, s.readManifest().nextSegmentId());
    }
  }

  @Test
  void flushedSequenceNeverGoesDown() throws IOException {
    try (RecordStore s = RecordStore.open(db())) {
      s.commit(flush(1, 0, 50));
      assertEquals(50, s.commit(flush(2, 0, 10)).flushedSequence());
    }
  }
}
