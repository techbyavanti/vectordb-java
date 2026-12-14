package dev.vectordb.server.dto;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One page of records in ID order.
 *
 * @param next the value of {@code after} for the next page, or null when this is the last page
 */
public record ScrollResponse(List<ScrolledRecordDto> records, @Nullable String next) {

  public ScrollResponse {
    records = List.copyOf(records);
  }
}
