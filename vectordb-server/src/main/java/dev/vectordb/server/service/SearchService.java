package dev.vectordb.server.service;

import dev.vectordb.Hit;
import dev.vectordb.server.dto.HitDto;
import dev.vectordb.server.dto.SearchMode;
import dev.vectordb.server.dto.SearchRequest;
import dev.vectordb.server.dto.SearchResponse;
import java.io.IOException;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/**
 * Search in the three query modes (ADR-0006, ADR-0009). The mode implementations are the {@link
 * ModeSearch} beans; the service checks at start that every {@link SearchMode} has exactly one.
 * Thread-safe.
 */
@Service
public class SearchService {

  private final CollectionRegistry registry;
  private final FilterTranslator filters;
  private final Limits limits;
  private final Map<SearchMode, ModeSearch> modes = new EnumMap<>(SearchMode.class);

  public SearchService(
      CollectionRegistry registry,
      FilterTranslator filters,
      Limits limits,
      List<ModeSearch> implementations) {
    this.registry = registry;
    this.filters = filters;
    this.limits = limits;
    for (ModeSearch m : implementations) {
      if (modes.put(m.mode(), m) != null) {
        throw new IllegalStateException("two implementations of search mode " + m.mode());
      }
    }
    EnumSet<SearchMode> missing = EnumSet.allOf(SearchMode.class);
    missing.removeAll(modes.keySet());
    if (!missing.isEmpty()) {
      throw new IllegalStateException("no implementation of search modes " + missing);
    }
  }

  /** Runs a search on the collection {@code name}. */
  public SearchResponse search(String name, SearchRequest request) throws IOException {
    limits.checkK(request.effectiveK());
    Map<String, Object> f = request.filter();
    @Nullable Predicate<Map<String, Object>> filter = f == null ? null : filters.translate(f);
    ModeSearch mode = Objects.requireNonNull(modes.get(request.mode()), "checked at start");
    List<Hit> hits = registry.call(name, c -> mode.search(c, request, filter));
    return new SearchResponse(
        hits.stream().map(h -> new HitDto(h.id(), h.score(), h.metadata())).toList());
  }
}
