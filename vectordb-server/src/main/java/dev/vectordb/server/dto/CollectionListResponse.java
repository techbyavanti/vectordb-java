package dev.vectordb.server.dto;

import java.util.List;

/** Body of {@code GET /v1/collections}, sorted by name. */
public record CollectionListResponse(List<CollectionResponse> collections) {

  public CollectionListResponse {
    collections = List.copyOf(collections);
  }
}
