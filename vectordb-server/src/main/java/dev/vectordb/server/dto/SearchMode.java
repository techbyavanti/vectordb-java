package dev.vectordb.server.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

/** The query mode of a search (ADR-0006). */
public enum SearchMode {
  /** Nearest vectors; needs {@code vector}. */
  @JsonProperty("vector")
  VECTOR,
  /** BM25 keyword search; needs {@code text}. */
  @JsonProperty("keyword")
  KEYWORD,
  /** Weighted RRF of vector and keyword search; needs {@code vector} and {@code text}. */
  @JsonProperty("hybrid")
  HYBRID
}
