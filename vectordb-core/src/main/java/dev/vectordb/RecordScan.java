package dev.vectordb;

import dev.vectordb.storage.RecordStore;
import dev.vectordb.storage.RecordStore.StoredRecord;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/**
 * Reads one page of records in ID order from the records table, with keyset paging (ADR-0009). It
 * reads one record more than the page size to know whether a next page exists, as Qdrant does. The
 * caller holds the writer lock and has drained the undrained operations, so the records table holds
 * the newest version of each ID. Not thread-safe.
 */
final class RecordScan {

  /**
   * Smallest number of rows read in one query, so a filter that matches few rows needs few queries.
   */
  static final int MIN_CHUNK = 1_024;

  private RecordScan() {}

  /**
   * Returns the live records after {@code after} that pass {@code filter}, up to {@code limit}.
   *
   * @param toRecord gives the full record, with its vector, of a stored record
   */
  static RecordPage page(
      RecordStore store,
      @Nullable String after,
      int limit,
      @Nullable Predicate<Map<String, Object>> filter,
      Function<StoredRecord, VectorRecord> toRecord)
      throws IOException {
    int wanted = limit + 1;
    int chunk = Math.max(wanted, MIN_CHUNK);
    List<StoredRecord> matches = new ArrayList<>(wanted);
    String cursor = after == null ? "" : after;
    while (matches.size() < wanted) {
      List<StoredRecord> rows = store.scan(cursor, chunk);
      for (StoredRecord r : rows) {
        if (matches.size() < wanted && (filter == null || filter.test(r.metadata()))) {
          matches.add(r);
        }
      }
      if (rows.size() < chunk) {
        break;
      }
      cursor = rows.getLast().id();
    }
    boolean more = matches.size() > limit;
    List<StoredRecord> page = more ? matches.subList(0, limit) : matches;
    List<VectorRecord> records = new ArrayList<>(page.size());
    for (StoredRecord r : page) {
      records.add(toRecord.apply(r));
    }
    return new RecordPage(records, more ? page.getLast().id() : null);
  }
}
