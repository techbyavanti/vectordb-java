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
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Keyword search (BM25, ADR-0006) on read-only connections to {@code collection.db}, so that
 * keyword searches run in parallel with each other and with the writer. SQLite in WAL mode lets
 * readers and one writer run at the same time; each search sees the last committed records-table
 * state.
 *
 * <p>The connections are a bounded pool: a search borrows one and returns it. Chroma keeps one read
 * connection per thread instead; with virtual threads that would not be bounded.
 *
 * <p>Thread-safe. {@link #close} waits for the searches that are running, and later searches throw
 * {@link IllegalStateException}.
 */
public final class KeywordReader implements Closeable {

  /** A metadata test on the encoded metadata of a match. */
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

  private static final String KEYWORD =
      """
      SELECT r.id, -bm25(records_fts), r.metadata FROM records_fts
      JOIN records r ON r.key = records_fts.rowid
      WHERE records_fts MATCH ? ORDER BY bm25(records_fts)
      """;

  /** One pooled connection and its prepared statement. */
  private record Reader(Connection connection, PreparedStatement keyword) {}

  private final List<Reader> all;
  private final BlockingQueue<Reader> idle;
  private final ReentrantReadWriteLock gate = new ReentrantReadWriteLock();
  private boolean closed; // guarded by gate

  private KeywordReader(List<Reader> readers) {
    this.all = List.copyOf(readers);
    this.idle = new ArrayBlockingQueue<>(readers.size(), false, readers);
  }

  /**
   * Opens {@code connections} read-only connections to an existing database. The writer must have
   * opened it first, so that the schema exists.
   */
  public static KeywordReader open(Path dbFile, int connections) throws IOException {
    Objects.requireNonNull(dbFile, "dbFile");
    if (connections < 1) {
      throw new IllegalArgumentException("connections must be at least 1");
    }
    List<Reader> readers = new ArrayList<>(connections);
    try {
      for (int i = 0; i < connections; i++) {
        Connection c = DriverManager.getConnection("jdbc:sqlite:" + dbFile.toAbsolutePath());
        try (Statement st = c.createStatement()) {
          st.execute("PRAGMA query_only = ON");
          st.execute("PRAGMA busy_timeout = 5000");
        }
        readers.add(new Reader(c, c.prepareStatement(KEYWORD)));
      }
      return new KeywordReader(readers);
    } catch (SQLException e) {
      IOException failure = new IOException("cannot open keyword readers on " + dbFile, e);
      closeAll(readers, failure);
      throw failure;
    }
  }

  /**
   * Records whose text matches any term of {@code query}, best BM25 score first. {@code accept}
   * sees the metadata encoding of each match in rank order; the search stops after {@code k}
   * accepted matches.
   *
   * @param query free text; each term is matched literally (FTS5 operators are not parsed)
   * @throws IllegalStateException if this reader is closed
   */
  public List<KeywordHit> keyword(String query, int k, MetadataFilter accept) throws IOException {
    String match = KeywordQuery.toFts5(query);
    List<KeywordHit> hits = new ArrayList<>();
    if (match.isEmpty() || k < 1) {
      return hits;
    }
    Lock read = gate.readLock();
    read.lock();
    try {
      if (closed) {
        throw new IllegalStateException("keyword reader is closed");
      }
      Reader r = borrow();
      try {
        r.keyword().setString(1, match);
        try (ResultSet rs = r.keyword().executeQuery()) {
          while (hits.size() < k && rs.next()) {
            byte[] meta = rs.getBytes(3);
            if (accept.test(meta)) {
              hits.add(new KeywordHit(rs.getString(1), rs.getDouble(2), meta));
            }
          }
        }
        return hits;
      } catch (SQLException e) {
        throw new IOException("keyword search failed", e);
      } finally {
        idle.add(r);
      }
    } finally {
      read.unlock();
    }
  }

  private Reader borrow() throws IOException {
    try {
      return idle.take();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted while waiting for a keyword reader", e);
    }
  }

  /** Waits for the running searches, then closes every connection. */
  @Override
  public void close() throws IOException {
    Lock write = gate.writeLock();
    write.lock();
    try {
      if (closed) {
        return;
      }
      closed = true;
      IOException failure = new IOException("cannot close keyword readers");
      closeAll(all, failure);
      if (failure.getSuppressed().length > 0) {
        throw failure;
      }
    } finally {
      write.unlock();
    }
  }

  private static void closeAll(List<Reader> readers, Exception failure) {
    for (Reader r : readers) {
      try {
        r.connection().close();
      } catch (SQLException e) {
        failure.addSuppressed(e);
      }
    }
  }
}
