package dev.vectordb.server.service;

import dev.vectordb.DurableCollection;
import dev.vectordb.Hit;
import dev.vectordb.server.dto.SearchMode;
import dev.vectordb.server.dto.SearchRequest;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** {@link SearchMode#VECTOR}: nearest vectors (ADR-0004). */
@Component
class VectorModeSearch implements ModeSearch {

  @Override
  public SearchMode mode() {
    return SearchMode.VECTOR;
  }

  @Override
  public List<Hit> search(
      DurableCollection collection,
      SearchRequest request,
      @Nullable Predicate<Map<String, Object>> filter)
      throws IOException {
    return collection.search(ModeSearch.requireVector(request), request.effectiveK(), filter);
  }
}
