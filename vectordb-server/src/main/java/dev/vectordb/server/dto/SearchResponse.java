package dev.vectordb.server.dto;

import java.util.List;

/** Search results, best first. */
public record SearchResponse(List<HitDto> hits) {

  public SearchResponse {
    hits = List.copyOf(hits);
  }
}
