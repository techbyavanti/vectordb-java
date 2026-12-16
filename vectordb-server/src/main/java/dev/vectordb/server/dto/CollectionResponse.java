package dev.vectordb.server.dto;

import java.util.List;

/**
 * A collection and its settings.
 *
 * @param records the number of live records
 * @param indexedFields the metadata fields with an index for filters, sorted
 */
public record CollectionResponse(
    String name, int dim, String metric, String storage, long records, List<String> indexedFields) {

  public CollectionResponse {
    indexedFields = List.copyOf(indexedFields);
  }
}
