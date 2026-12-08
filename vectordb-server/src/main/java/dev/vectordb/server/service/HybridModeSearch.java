package dev.vectordb.server.service;

import dev.vectordb.DurableCollection;
import dev.vectordb.FusionOptions;
import dev.vectordb.Hit;
import dev.vectordb.server.dto.FusionSettings;
import dev.vectordb.server.dto.SearchMode;
import dev.vectordb.server.dto.SearchRequest;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * {@link SearchMode#HYBRID}: weighted RRF of vector and keyword search (ADR-0006). Absent fusion
 * settings take {@link FusionOptions#DEFAULT}; {@code candidateK} is at least {@code k}.
 */
@Component
class HybridModeSearch implements ModeSearch {

  @Override
  public SearchMode mode() {
    return SearchMode.HYBRID;
  }

  @Override
  public List<Hit> search(
      DurableCollection collection,
      SearchRequest request,
      @Nullable Predicate<Map<String, Object>> filter)
      throws IOException {
    int k = request.effectiveK();
    return collection.searchHybrid(
        ModeSearch.requireVector(request),
        ModeSearch.requireText(request),
        k,
        filter,
        fusion(request.fusion(), k));
  }

  static FusionOptions fusion(@Nullable FusionSettings s, int k) {
    FusionOptions d = FusionOptions.DEFAULT;
    if (s == null) {
      return d.withCandidateK(Math.max(k, d.candidateK()));
    }
    int candidateK = s.candidateK() == null ? Math.max(k, d.candidateK()) : s.candidateK();
    return new FusionOptions(
        s.rrfK() == null ? d.rrfK() : s.rrfK(),
        candidateK,
        s.vectorWeight() == null ? d.vectorWeight() : s.vectorWeight(),
        s.keywordWeight() == null ? d.keywordWeight() : s.keywordWeight());
  }
}
