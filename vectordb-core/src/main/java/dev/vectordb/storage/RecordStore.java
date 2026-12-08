package dev.vectordb.storage;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The collection's SQLite database, {@code collection.db} (ADR-0001 decisions 2 and 7, ADR-0003):
 * the collection settings, the records table, and the {@link Manifest}.
 *
 * <p>One row per record ID. The row holds the newest version (sequence number, metadata, text, or a
 * delete mark), and the location of the newest <em>flushed</em> version (segment, row, and its
 * sequence number {@code seg_seq}). When {@code seg_seq < seq}, the segment row is stale: it is a
 * pending tombstone that the next flush commits. A deleted ID keeps a marked row until the flush
 * that commits its tombstone. So the pending tombstones can always be rebuilt from this table, also
 * after a crash.
 *
 * <p>Write order rule: call {@link #apply} only for operations whose WAL frame is already durable
 * ({@link WalWriter#sync} has returned). The records table is then never ahead of the WAL, in both
 * durability modes.
 *
 * <p>Idempotent replay: an upsert or a delete changes a row only when its sequence number is higher
 * than the stored one. Replaying all WAL frames above the last flushed sequence number, in order,
 * gives the same final table, however much of the replay was already applied.
 *
 * <p>Commit point: {@link #commit} changes the manifest and the record locations of a flush or a
 * compaction in one transaction. Call it only after every new file and the directory are forced.
 *
 * <p>Sync rule. SQLite runs with {@code journal_mode=WAL} and {@code fullfsync=ON} (macOS: {@code
 * F_FULLFSYNC}, which flushes the drive cache; a plain {@code fsync} does not). Commit points (the
 * schema, settings, and {@link #commit}) use {@code synchronous=FULL}: they survive a power loss,
 * and so does every earlier transaction, because the sync covers the whole SQLite WAL. Records
 * table batches ({@link #apply}) use {@code synchronous=NORMAL}: a power loss can roll back the
 * last ones, and the WAL replay on open writes them again.
 *
 * <p>This class is not thread-safe. The single writer thread of a collection owns it.
 */
public final class RecordStore implements Closeable {

  /** Schema version written to {@code PRAGMA user_version}. */
  public static final int SCHEMA_VERSION = 2;

  /** Where a flushed record version is. */
  public record Location(long segment, int row) {}

  /**
   * One live record.
   *
   * @param location where this version is, or null while this version is only in the memtable
   */
  public record StoredRecord(
      String id,
      long sequence,
      Map<String, Object> metadata,
      @Nullable String text,
      @Nullable Location location) {}

  /** Numbered migrations. Migration {@code i} moves the schema from version {@code i} to i + 1. */
  private static final List<List<String>> MIGRATIONS =
      List.of(
          List.of(
              "CREATE TABLE settings (key TEXT PRIMARY KEY, value TEXT NOT NULL)",
              """
              CREATE TABLE records (
                key INTEGER PRIMARY KEY,
                id TEXT NOT NULL UNIQUE,
                seq INTEGER NOT NULL,
                deleted INTEGER NOT NULL CHECK (deleted IN (0, 1)),
                metadata BLOB NOT NULL,
                text TEXT,
                segment INTEGER,
                seg_row INTEGER,
                seg_seq INTEGER,
                CHECK ((segment IS NULL) = (seg_row IS NULL)),
                CHECK ((segment IS NULL) = (seg_seq IS NULL)),
                CHECK (seg_seq IS NULL OR seg_seq <= seq)
              )
              """,
              "CREATE INDEX records_location ON records (segment, seg_row)"
                  + " WHERE segment IS NOT NULL",
              "CREATE INDEX records_stale ON records (segment, seg_row) WHERE seg_seq < seq",
              "CREATE INDEX records_deleted ON records (seq) WHERE deleted = 1",
              """
              CREATE TABLE manifest (
                singleton INTEGER PRIMARY KEY CHECK (singleton = 1),
                generation INTEGER NOT NULL,
                flushed_seq INTEGER NOT NULL,
                next_segment INTEGER NOT NULL
              )
              """,
              "INSERT INTO manifest VALUES (1, 0, 0, 1)",
              """
              CREATE TABLE segments (
                id INTEGER PRIMARY KEY,
                rows INTEGER NOT NULL CHECK (rows >= 0),
                del_gen INTEGER NOT NULL CHECK (del_gen >= 0),
                del_rows INTEGER NOT NULL CHECK (del_rows BETWEEN 0 AND rows)
              )
              """),
          // Version 2: keyword index (ADR-0006). A contentless-delete FTS5 table keyed by
          // records.key; triggers keep it in step in the same transaction. A delete sets text to
          // NULL, so exactly the rows with text are indexed, and BM25 counts only those.
          List.of(
              """
              CREATE VIRTUAL TABLE records_fts USING fts5(
                text, content='', contentless_delete=1,
                tokenize='unicode61 remove_diacritics 2')
              """,
              """
              CREATE TRIGGER records_fts_insert AFTER INSERT ON records
              WHEN new.text IS NOT NULL BEGIN
                INSERT INTO records_fts (rowid, text) VALUES (new.key, new.text);
              END
              """,
              """
              CREATE TRIGGER records_fts_update AFTER UPDATE OF text ON records BEGIN
                DELETE FROM records_fts WHERE rowid = old.key AND old.text IS NOT NULL;
                INSERT INTO records_fts (rowid, text)
                  SELECT new.key, new.text WHERE new.text IS NOT NULL;
              END
              """,
              """
              CREATE TRIGGER records_fts_delete AFTER DELETE ON records
              WHEN old.text IS NOT NULL BEGIN
                DELETE FROM records_fts WHERE rowid = old.key;
              END
              """,
              """
              INSERT INTO records_fts (rowid, text)
                SELECT key, text FROM records WHERE text IS NOT NULL
              """));

  private static final String UPSERT =
      """
      INSERT INTO records (id, seq, deleted, metadata, text) VALUES (?, ?, 0, ?, ?)
      ON CONFLICT (id) DO UPDATE SET
        seq = excluded.seq, deleted = 0, metadata = excluded.metadata, text = excluded.text
      WHERE records.seq < excluded.seq
      """;

  private static final String DELETE =
      """
      INSERT INTO records (id, seq, deleted, metadata, text) VALUES (?, ?, 1, x'', NULL)
      ON CONFLICT (id) DO UPDATE SET
        seq = excluded.seq, deleted = 1, metadata = x'', text = NULL
      WHERE records.seq < excluded.seq
      """;

  private static final String GET =
      "SELECT seq, metadata, text, segment, seg_row, seg_seq FROM records"
          + " WHERE id = ? AND deleted = 0";

  private static final String KEYWORD =
      """
      SELECT r.id, -bm25(records_fts), r.metadata FROM records_fts
      JOIN records r ON r.key = records_fts.rowid
      WHERE records_fts MATCH ? ORDER BY bm25(records_fts)
      """;

  private static final String STALE_ROW =
      "SELECT segment, seg_row FROM records WHERE id = ? AND seg_seq < seq";

  private final Connection connection;
  private final PreparedStatement upsert;
  private final PreparedStatement delete;
  private final PreparedStatement get;
  private final PreparedStatement staleRow;
  private final PreparedStatement keyword;

  private RecordStore(Connection connection) throws SQLException {
    this.connection = connection;
    this.upsert = connection.prepareStatement(UPSERT);
    this.delete = connection.prepareStatement(DELETE);
    this.get = connection.prepareStatement(GET);
    this.staleRow = connection.prepareStatement(STALE_ROW);
    this.keyword = connection.prepareStatement(KEYWORD);
  }

  /**
   * Opens or creates the database file and applies pending schema migrations.
   *
   * @throws IOException if the file cannot be opened, or its schema version is newer than this code
   *     supports
   */
  public static RecordStore open(Path dbFile) throws IOException {
    Objects.requireNonNull(dbFile, "dbFile");
    Connection c;
    try {
      c = DriverManager.getConnection("jdbc:sqlite:" + dbFile.toAbsolutePath());
    } catch (SQLException e) {
      throw new IOException("cannot open " + dbFile, e);
    }
    try {
      try (Statement st = c.createStatement()) {
        st.execute("PRAGMA journal_mode=WAL");
        st.execute("PRAGMA fullfsync=ON");
        st.execute("PRAGMA synchronous=FULL");
        migrate(c);
        st.execute("PRAGMA synchronous=NORMAL");
      }
      c.setAutoCommit(false);
      return new RecordStore(c);
    } catch (SQLException e) {
      closeAfter(c, e);
      throw new IOException("cannot open " + dbFile, e);
    } catch (IOException | RuntimeException e) {
      closeAfter(c, e);
      throw e;
    }
  }

  private static void closeAfter(Connection c, Exception cause) {
    try {
      c.close();
    } catch (SQLException closeFailure) {
      cause.addSuppressed(closeFailure);
    }
  }

  private static void migrate(Connection c) throws SQLException, IOException {
    int version;
    try (Statement st = c.createStatement();
        ResultSet rs = st.executeQuery("PRAGMA user_version")) {
      rs.next();
      version = rs.getInt(1);
    }
    if (version > SCHEMA_VERSION) {
      throw new IOException(
          "schema version " + version + " is newer than supported version " + SCHEMA_VERSION);
    }
    c.setAutoCommit(false);
    try (Statement st = c.createStatement()) {
      for (int v = version; v < SCHEMA_VERSION; v++) {
        for (String sql : MIGRATIONS.get(v)) {
          st.execute(sql);
        }
        st.execute("PRAGMA user_version = " + (v + 1));
      }
      c.commit();
    } catch (SQLException e) {
      c.rollback();
      throw e;
    } finally {
      c.setAutoCommit(true);
    }
  }

  // ----- settings ---------------------------------------------------------

  /** Returns a collection setting, or empty when it is not set. */
  public Optional<String> setting(String key) throws IOException {
    try {
      Optional<String> value;
      try (PreparedStatement st =
          connection.prepareStatement("SELECT value FROM settings WHERE key = ?")) {
        st.setString(1, key);
        try (ResultSet rs = st.executeQuery()) {
          value = rs.next() ? Optional.of(rs.getString(1)) : Optional.empty();
        }
      }
      connection.commit();
      return value;
    } catch (SQLException e) {
      throw new IOException("settings read failed for " + key, e);
    }
  }

  /**
   * Stores settings in one transaction.
   *
   * @throws IOException if a key is already set (nothing is written)
   */
  public void putSettings(Map<String, String> settings) throws IOException {
    try {
      beginSynced();
      try (PreparedStatement st =
          connection.prepareStatement("INSERT INTO settings (key, value) VALUES (?, ?)")) {
        for (Map.Entry<String, String> e : settings.entrySet()) {
          st.setString(1, e.getKey());
          st.setString(2, e.getValue());
          st.executeUpdate();
        }
      }
      commitSynced();
    } catch (SQLException e) {
      rollbackAfter(e);
      throw new IOException("settings write failed", e);
    }
  }

  /** Sets or replaces one setting, for a value that can change between opens. */
  public void replaceSetting(String key, String value) throws IOException {
    try {
      beginSynced();
      try (PreparedStatement st =
          connection.prepareStatement(
              "INSERT OR REPLACE INTO settings (key, value) VALUES (?, ?)")) {
        st.setString(1, key);
        st.setString(2, value);
        st.executeUpdate();
      }
      commitSynced();
    } catch (SQLException e) {
      rollbackAfter(e);
      throw new IOException("settings write failed: " + key, e);
    }
  }

  // ----- records ----------------------------------------------------------

  /** {@link #apply(List)} for one batch. For tests. */
  void apply(long firstSequence, List<? extends WalOperation> operations) throws IOException {
    apply(List.of(new WalBatch(firstSequence, List.copyOf(operations))));
  }

  /**
   * Applies WAL batches, in order, in one transaction: all or nothing.
   *
   * @throws IllegalArgumentException if a metadata value has an unsupported type (nothing is
   *     written)
   */
  public void apply(List<WalBatch> batches) throws IOException {
    if (batches.isEmpty()) {
      return;
    }
    long firstSequence = batches.getFirst().firstSequence();
    try {
      for (WalBatch batch : batches) {
        applyBatch(batch);
      }
      connection.commit();
    } catch (SQLException e) {
      rollbackAfter(e);
      throw new IOException("records table write failed at sequence " + firstSequence, e);
    } catch (RuntimeException e) {
      rollbackAfter(e);
      throw e;
    }
  }

  private void applyBatch(WalBatch batch) throws SQLException {
    long seq = batch.firstSequence();
    for (WalOperation op : batch.operations()) {
      switch (op) {
        case WalOperation.Upsert u -> {
          upsert.setString(1, u.id());
          upsert.setLong(2, seq);
          upsert.setBytes(3, MetadataCodec.encode(u.metadata()));
          if (u.text() == null) {
            upsert.setNull(4, Types.VARCHAR);
          } else {
            upsert.setString(4, u.text());
          }
          upsert.executeUpdate();
        }
        case WalOperation.Delete d -> {
          delete.setString(1, d.id());
          delete.setLong(2, seq);
          delete.executeUpdate();
        }
      }
      seq++;
    }
  }

  /**
   * Starts a transaction whose commit uses {@code synchronous=FULL}. End it with {@link
   * #commitSynced} or {@link #rollbackAfter}. See the sync rule in the class comment.
   */
  private void beginSynced() throws SQLException {
    setSynchronous("FULL");
  }

  /**
   * Commits a {@link #beginSynced} transaction: it, and every earlier one, survive a power loss.
   *
   * @throws SQLException if the commit fails (the caller rolls back)
   * @throws IOException if the commit succeeded but the sync level could not be set back; it is not
   *     a {@code SQLException}, so the caller does not roll back or report a failed commit
   */
  private void commitSynced() throws SQLException, IOException {
    connection.commit();
    try {
      setSynchronous("NORMAL");
    } catch (SQLException e) {
      throw new IOException("committed, but the SQLite sync level was not set back to NORMAL", e);
    }
  }

  /** SQLite refuses this pragma inside a transaction, so auto-commit is on while it runs. */
  private void setSynchronous(String level) throws SQLException {
    connection.setAutoCommit(true);
    try (Statement st = connection.createStatement()) {
      st.execute("PRAGMA synchronous=" + level);
    } finally {
      connection.setAutoCommit(false);
    }
  }

  private void rollbackAfter(Exception cause) {
    try {
      connection.rollback();
      setSynchronous("NORMAL");
    } catch (SQLException rollbackFailure) {
      cause.addSuppressed(rollbackFailure);
    }
  }

  /** Returns the live record {@code id}, or empty when the ID has no live record. */
  public Optional<StoredRecord> get(String id) throws IOException {
    Objects.requireNonNull(id, "id");
    try {
      get.setString(1, id);
      try (ResultSet rs = get.executeQuery()) {
        if (!rs.next()) {
          return Optional.empty();
        }
        long seq = rs.getLong(1);
        Map<String, Object> metadata = MetadataCodec.decode(rs.getBytes(2));
        String text = rs.getString(3);
        long segment = rs.getLong(4);
        boolean flushed = !rs.wasNull() && rs.getLong(6) == seq;
        Location location = flushed ? new Location(segment, rs.getInt(5)) : null;
        return Optional.of(new StoredRecord(id, seq, metadata, text, location));
      } finally {
        connection.commit(); // ends the read transaction, so the SQLite WAL can be checkpointed
      }
    } catch (SQLException e) {
      throw new IOException("records table read failed for id " + id, e);
    }
  }

  /**
   * Returns the segment row of {@code id} when it holds an older version than the newest one: a
   * pending tombstone.
   */
  public Optional<Location> staleRow(String id) throws IOException {
    try {
      staleRow.setString(1, id);
      try (ResultSet rs = staleRow.executeQuery()) {
        return rs.next()
            ? Optional.of(new Location(rs.getLong(1), rs.getInt(2)))
            : Optional.empty();
      } finally {
        connection.commit();
      }
    } catch (SQLException e) {
      throw new IOException("records table read failed for id " + id, e);
    }
  }

  /** Returns every pending tombstone: segment rows that hold an older version of their ID. */
  public List<Location> staleRows() throws IOException {
    try {
      List<Location> rows = new ArrayList<>();
      try (Statement st = connection.createStatement();
          ResultSet rs =
              st.executeQuery("SELECT segment, seg_row FROM records WHERE seg_seq < seq")) {
        while (rs.next()) {
          rows.add(new Location(rs.getLong(1), rs.getInt(2)));
        }
      }
      connection.commit();
      return rows;
    } catch (SQLException e) {
      throw new IOException("records table read failed", e);
    }
  }

  /** Number of live records. */
  public long count() throws IOException {
    return Long.parseLong(queryOne("SELECT count(*) FROM records WHERE deleted = 0"));
  }

  /** Tests the metadata encoding of a record ({@link MetadataCodec}). */
  @FunctionalInterface
  public interface MetadataFilter {
    boolean test(byte[] metadata) throws IOException;
  }

  /**
   * A keyword hit.
   *
   * @param score FTS5 {@code bm25()} negated, so higher is better
   */
  @SuppressWarnings("ArrayRecordComponent") // internal; the encoding is decoded once
  public record KeywordHit(String id, double score, byte[] metadata) {}

  /**
   * Keyword search (ADR-0006): records whose text matches any term of {@code query}, best BM25
   * score first. {@code accept} sees the metadata encoding of each match in rank order; the search
   * stops after {@code k} accepted matches.
   *
   * @param query free text; each term is matched literally (FTS5 operators are not parsed)
   */
  public List<KeywordHit> keyword(String query, int k, MetadataFilter accept) throws IOException {
    String match = KeywordQuery.toFts5(query);
    List<KeywordHit> hits = new ArrayList<>();
    if (match.isEmpty() || k < 1) {
      return hits;
    }
    try {
      keyword.setString(1, match);
      try (ResultSet rs = keyword.executeQuery()) {
        while (hits.size() < k && rs.next()) {
          byte[] meta = rs.getBytes(3);
          if (accept.test(meta)) {
            hits.add(new KeywordHit(rs.getString(1), rs.getDouble(2), meta));
          }
        }
      }
      connection.commit(); // ends the read transaction
      return hits;
    } catch (SQLException e) {
      throw new IOException("keyword search failed", e);
    }
  }

  /**
   * Checks the keyword index: the FTS5 integrity check, and the indexed rows are exactly the
   * records with text. For tests.
   */
  void checkKeywordIndex() throws IOException {
    try (Statement st = connection.createStatement()) {
      st.execute("INSERT INTO records_fts (records_fts) VALUES ('integrity-check')");
      try (ResultSet rs =
          st.executeQuery(
              """
              SELECT (SELECT count(*) FROM records_fts),
                     (SELECT count(*) FROM records WHERE text IS NOT NULL),
                     (SELECT count(*) FROM records_fts f JOIN records r ON r.key = f.rowid
                       WHERE r.text IS NOT NULL)
              """)) {
        rs.next();
        long indexed = rs.getLong(1);
        if (indexed != rs.getLong(2) || indexed != rs.getLong(3)) {
          throw new IOException("keyword index rows do not match the records with text");
        }
      }
      connection.commit();
    } catch (SQLException e) {
      throw new IOException("keyword index check failed", e);
    }
  }

  /** Highest sequence number in the records table, or 0 when it is empty. */
  public long maxSequence() throws IOException {
    return Long.parseLong(queryOne("SELECT coalesce(max(seq), 0) FROM records"));
  }

  // ----- manifest ---------------------------------------------------------

  /** Reads the committed manifest. */
  public Manifest readManifest() throws IOException {
    try {
      Manifest m = readManifestInTransaction();
      connection.commit(); // ends the read transaction
      return m;
    } catch (SQLException e) {
      throw new IOException("manifest read failed", e);
    }
  }

  private Manifest readManifestInTransaction() throws SQLException {
    long generation;
    long flushed;
    long next;
    try (Statement st = connection.createStatement();
        ResultSet rs =
            st.executeQuery("SELECT generation, flushed_seq, next_segment FROM manifest")) {
      rs.next();
      generation = rs.getLong(1);
      flushed = rs.getLong(2);
      next = rs.getLong(3);
    }
    List<Manifest.SegmentEntry> segments = new ArrayList<>();
    try (Statement st = connection.createStatement();
        ResultSet rs =
            st.executeQuery("SELECT id, rows, del_gen, del_rows FROM segments ORDER BY id")) {
      while (rs.next()) {
        segments.add(
            new Manifest.SegmentEntry(rs.getLong(1), rs.getInt(2), rs.getLong(3), rs.getInt(4)));
      }
    }
    return new Manifest(generation, flushed, next, segments);
  }

  /**
   * Commits a flush or a compaction in one transaction: the segment list, the deleted-rows
   * generations, the record locations, and the flushed sequence number. Then it removes the rows of
   * deleted IDs at or below the flushed sequence number, because their tombstones are now
   * committed. The manifest generation goes up by one.
   *
   * <p>A location {@code (id, sequence)} applies when the stored flushed version of the ID is not
   * newer than {@code sequence}.
   *
   * @return the new manifest
   * @throws IllegalArgumentException if the commit does not fit the current manifest: an added
   *     segment ID below {@code nextSegmentId}, a removed or changed segment that is not live, a
   *     delete generation that is not higher than the live one, or a location in a segment that is
   *     not live after the commit (nothing is written)
   * @throws IllegalStateException if a record still points to a removed segment (nothing is
   *     written)
   */
  public Manifest commit(Manifest.Commit commit) throws IOException {
    Objects.requireNonNull(commit, "commit");
    try {
      beginSynced();
      Manifest current = readManifestInTransaction();
      Set<Long> live = new HashSet<>();
      for (Manifest.SegmentEntry s : current.segments()) {
        live.add(s.id());
      }
      long next = current.nextSegmentId();
      for (long id : commit.removedSegments()) {
        if (!live.remove(id)) {
          throw new IllegalArgumentException("removed segment " + id + " is not live");
        }
      }
      for (Manifest.SegmentEntry s : commit.addedSegments()) {
        if (s.id() < current.nextSegmentId() || !live.add(s.id())) {
          throw new IllegalArgumentException("segment ID " + s.id() + " was already used");
        }
        next = Math.max(next, s.id() + 1);
      }
      for (Manifest.DeleteGeneration g : commit.deleteGenerations()) {
        Manifest.SegmentEntry s =
            current
                .segment(g.segment())
                .filter(e -> live.contains(e.id()))
                .orElseThrow(
                    () -> new IllegalArgumentException("segment " + g.segment() + " is not live"));
        if (g.generation() <= s.deleteGeneration() || g.deletedRows() > s.rows()) {
          throw new IllegalArgumentException("invalid delete generation for segment " + s.id());
        }
      }
      for (Manifest.RecordLocation l : commit.locations()) {
        if (!live.contains(l.segment())) {
          throw new IllegalArgumentException("location in segment " + l.segment() + " not live");
        }
      }
      long flushed = Math.max(current.flushedSequence(), commit.flushedSequence());

      try (PreparedStatement add =
              connection.prepareStatement("INSERT INTO segments VALUES (?, ?, ?, ?)");
          PreparedStatement gen =
              connection.prepareStatement(
                  "UPDATE segments SET del_gen = ?, del_rows = ? WHERE id = ?");
          PreparedStatement loc =
              connection.prepareStatement(
                  "UPDATE records SET segment = ?, seg_row = ?, seg_seq = ?"
                      + " WHERE id = ? AND seq >= ? AND (seg_seq IS NULL OR seg_seq <= ?)");
          PreparedStatement purge =
              connection.prepareStatement("DELETE FROM records WHERE deleted = 1 AND seq <= ?");
          PreparedStatement del = connection.prepareStatement("DELETE FROM segments WHERE id = ?");
          PreparedStatement orphan =
              connection.prepareStatement(
                  "SELECT EXISTS (SELECT 1 FROM records WHERE segment = ?)");
          PreparedStatement state =
              connection.prepareStatement(
                  "UPDATE manifest SET generation = generation + 1,"
                      + " flushed_seq = ?, next_segment = ?")) {
        for (Manifest.SegmentEntry s : commit.addedSegments()) {
          add.setLong(1, s.id());
          add.setInt(2, s.rows());
          add.setLong(3, s.deleteGeneration());
          add.setInt(4, s.deletedRows());
          add.executeUpdate();
        }
        for (Manifest.DeleteGeneration g : commit.deleteGenerations()) {
          gen.setLong(1, g.generation());
          gen.setInt(2, g.deletedRows());
          gen.setLong(3, g.segment());
          gen.executeUpdate();
        }
        for (Manifest.RecordLocation l : commit.locations()) {
          loc.setLong(1, l.segment());
          loc.setInt(2, l.row());
          loc.setLong(3, l.sequence());
          loc.setString(4, l.id());
          loc.setLong(5, l.sequence());
          loc.setLong(6, l.sequence());
          loc.addBatch();
        }
        loc.executeBatch();
        purge.setLong(1, flushed);
        purge.executeUpdate();
        for (long id : commit.removedSegments()) {
          del.setLong(1, id);
          del.executeUpdate();
          orphan.setLong(1, id);
          try (ResultSet rs = orphan.executeQuery()) {
            rs.next();
            if (rs.getBoolean(1)) {
              throw new IllegalStateException("records still point to removed segment " + id);
            }
          }
        }
        state.setLong(1, flushed);
        state.setLong(2, next);
        state.executeUpdate();
      }
      Manifest committed = readManifestInTransaction();
      commitSynced();
      return committed;
    } catch (SQLException e) {
      rollbackAfter(e);
      throw new IOException("manifest commit failed", e);
    } catch (RuntimeException e) {
      rollbackAfter(e);
      throw e;
    }
  }

  // ----- helpers ----------------------------------------------------------

  /** Runs a read-only {@code PRAGMA} and returns its first column as text. For tests. */
  String pragma(String name) throws IOException {
    return queryOne("PRAGMA " + name);
  }

  /** Runs a query that returns one value, then ends the read transaction. */
  private String queryOne(String sql) throws IOException {
    try {
      String value;
      try (Statement st = connection.createStatement();
          ResultSet rs = st.executeQuery(sql)) {
        rs.next();
        value = Objects.requireNonNull(rs.getString(1), sql);
      }
      connection.commit(); // after the result set closes; SQLite refuses a commit while it is open
      return value;
    } catch (SQLException e) {
      throw new IOException("query failed: " + sql, e);
    }
  }

  @Override
  public void close() throws IOException {
    try (connection) {
      upsert.close();
      delete.close();
      get.close();
      staleRow.close();
      keyword.close();
      connection.rollback();
    } catch (SQLException e) {
      throw new IOException("cannot close the collection database", e);
    }
  }
}
