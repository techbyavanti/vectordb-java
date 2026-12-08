package dev.vectordb.storage;

import java.io.IOException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/**
 * The schema of {@code collection.db} as numbered migrations (ADR-0003). The schema version is the
 * number of migrations, so a schema change is one new list entry. Opening an older database applies
 * the missing migrations in one transaction; a newer database is refused.
 */
final class SchemaMigrations {

  /** Migration {@code i} moves the schema from version {@code i} to i + 1. */
  private static final List<List<String>> STEPS =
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
              """),
          // Version 3: the number of records that contain each term, for keyword search that leaves
          // out terms in at least half of the records (ADR-0006). fts5vocab reads the FTS5 index.
          List.of("CREATE VIRTUAL TABLE records_fts_vocab USING fts5vocab(records_fts, 'row')"));

  /** The schema version of this code, stored in {@code PRAGMA user_version}. */
  static final int VERSION = STEPS.size();

  private SchemaMigrations() {}

  /**
   * Applies the missing migrations to {@code c}, in one transaction.
   *
   * @throws IOException if the database has a newer schema version than {@link #VERSION}
   */
  static void apply(Connection c) throws SQLException, IOException {
    int version;
    try (Statement st = c.createStatement();
        ResultSet rs = st.executeQuery("PRAGMA user_version")) {
      rs.next();
      version = rs.getInt(1);
    }
    if (version > VERSION) {
      throw new IOException(
          "schema version " + version + " is newer than supported version " + VERSION);
    }
    c.setAutoCommit(false);
    try (Statement st = c.createStatement()) {
      for (int v = version; v < VERSION; v++) {
        for (String sql : STEPS.get(v)) {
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
}
