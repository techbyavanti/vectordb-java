package dev.vectordb.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Checks the SQLite features that ADR-0003 needs from the bundled driver. */
class SqliteDriverTest {

  @TempDir Path dir;

  @Test
  void driverHasFts5WithBm25() throws SQLException {
    try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("t.db"));
        Statement st = c.createStatement()) {
      st.execute("CREATE VIRTUAL TABLE docs USING fts5(body)");
      st.execute("INSERT INTO docs(body) VALUES ('vector search'), ('keyword search engine')");
      try (ResultSet rs =
          st.executeQuery(
              "SELECT count(*) FROM docs WHERE docs MATCH 'engine' AND bm25(docs) < 0")) {
        rs.next();
        assertEquals(1, rs.getInt(1));
      }
    }
  }

  @Test
  void driverHasJsonFunctions() throws SQLException {
    try (Connection c = DriverManager.getConnection("jdbc:sqlite::memory:");
        Statement st = c.createStatement();
        ResultSet rs = st.executeQuery("SELECT json_extract('{\"a\": 2}', '$.a')")) {
      rs.next();
      assertEquals(2, rs.getInt(1));
    }
  }
}
