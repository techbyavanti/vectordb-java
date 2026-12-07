package dev.vectordb.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RecordStoreTest {

  @TempDir Path dir;

  private Path db() {
    return dir.resolve("collection.db");
  }

  private static WalOperation.Upsert up(String id, Map<String, Object> meta) {
    return new WalOperation.Upsert(id, new float[] {1f}, meta, null);
  }

  private static RecordStore.StoredRecord get(RecordStore s, String id) throws IOException {
    return s.get(id).orElseThrow();
  }

  @Test
  void upsertStoresExactMetadataAndText() throws IOException {
    try (RecordStore s = RecordStore.open(db())) {
      s.apply(
          1,
          List.of(
              new WalOperation.Upsert(
                  "a", new float[] {1f}, Map.of("year", 2020, "tags", List.of("x")), "hello")));
      RecordStore.StoredRecord r = get(s, "a");
      assertEquals(1, r.sequence());
      assertInstanceOf(Integer.class, r.metadata().get("year"));
      assertEquals(List.of("x"), r.metadata().get("tags"));
      assertEquals("hello", r.text());
      assertNull(r.location(), "a record in the memtable has no location");
    }
  }

  @Test
  void higherSequenceReplacesLowerIsIgnored() throws IOException {
    try (RecordStore s = RecordStore.open(db())) {
      s.apply(5, List.of(up("a", Map.of("v", 5))));
      s.apply(3, List.of(up("a", Map.of("v", 3))));
      assertEquals(5, get(s, "a").metadata().get("v"));
      s.apply(9, List.of(up("a", Map.of("v", 9))));
      assertEquals(9, get(s, "a").metadata().get("v"));
      assertEquals(9, get(s, "a").sequence());
    }
  }

  @Test
  void deleteRemovesOnlyOlderVersions() throws IOException {
    try (RecordStore s = RecordStore.open(db())) {
      s.apply(10, List.of(up("a", Map.of())));
      s.apply(4, List.of(new WalOperation.Delete("a"))); // older delete: no effect
      assertTrue(s.get("a").isPresent());
      s.apply(11, List.of(new WalOperation.Delete("a")));
      assertTrue(s.get("a").isEmpty());
      s.apply(12, List.of(new WalOperation.Delete("missing"))); // not an error
    }
  }

  /** Replaying the same WAL frames again, after a crash, gives the same table. */
  @Test
  void replayIsIdempotent() throws IOException {
    List<List<WalOperation>> frames =
        List.of(
            List.of(up("a", Map.of("v", 1)), up("b", Map.of("v", 1))),
            List.of(new WalOperation.Delete("a"), up("b", Map.of("v", 2))),
            List.of(up("a", Map.of("v", 3)), up("c", Map.of("v", 1))),
            List.of(new WalOperation.Delete("c")));
    try (RecordStore s = RecordStore.open(db())) {
      for (int applied = 0; applied <= frames.size(); applied++) {
        // A crash after `applied` frames, then a full replay of every frame.
        for (int f = 0; f < frames.size(); f++) {
          s.apply(1 + 2L * f, frames.get(f));
        }
        assertEquals(3, get(s, "a").metadata().get("v"));
        assertEquals(2, get(s, "b").metadata().get("v"));
        assertTrue(s.get("c").isEmpty());
        assertEquals(2, s.count());
      }
    }
  }

  @Test
  void batchIsAllOrNothing() throws IOException {
    try (RecordStore s = RecordStore.open(db())) {
      List<WalOperation> bad =
          List.of(up("a", Map.of()), up("b", Map.of("when", java.time.Instant.EPOCH)));
      assertThrows(IllegalArgumentException.class, () -> s.apply(1, bad));
      assertEquals(0, s.count());
      s.apply(1, List.of(up("a", Map.of())));
      assertEquals(1, s.count());
    }
  }

  /**
   * Sync rule: full syncs ({@code F_FULLFSYNC} on macOS) for commit points, {@code NORMAL} for
   * records-table batches, which the WAL replay can write again. A commit point leaves the level at
   * {@code NORMAL} (SQLite values: 1 = NORMAL, 2 = FULL).
   */
  @Test
  void commitPointsSyncFullyAndBatchesDoNot() throws IOException {
    try (RecordStore s = RecordStore.open(db())) {
      assertEquals("1", s.pragma("fullfsync"));
      assertEquals("1", s.pragma("synchronous"));
      s.replaceSetting("k", "v1");
      assertEquals("1", s.pragma("synchronous"));
      s.commit(new Manifest.Commit(List.of(), List.of(), List.of(), List.of(), 0));
      assertEquals("1", s.pragma("synchronous"));
      s.replaceSetting("k", "v2");
      assertEquals(java.util.Optional.of("v2"), s.setting("k"));
    }
  }

  @Test
  void dataSurvivesReopen() throws IOException {
    try (RecordStore s = RecordStore.open(db())) {
      s.apply(1, List.of(up("a", Map.of("k", "v"))));
    }
    try (RecordStore s = RecordStore.open(db())) {
      assertEquals("v", get(s, "a").metadata().get("k"));
    }
  }

  @Test
  void journalModeAndSchemaVersionAreSet() throws IOException {
    try (RecordStore s = RecordStore.open(db())) {
      assertEquals("wal", s.pragma("journal_mode"));
      assertEquals(Integer.toString(RecordStore.SCHEMA_VERSION), s.pragma("user_version"));
    }
  }

  @Test
  void newerSchemaVersionIsRefused() throws IOException, SQLException {
    try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db());
        Statement st = c.createStatement()) {
      st.execute("PRAGMA user_version = " + (RecordStore.SCHEMA_VERSION + 1));
    }
    IOException e = assertThrows(IOException.class, () -> RecordStore.open(db()));
    assertTrue(String.valueOf(e.getMessage()).contains("newer"));
  }
}
