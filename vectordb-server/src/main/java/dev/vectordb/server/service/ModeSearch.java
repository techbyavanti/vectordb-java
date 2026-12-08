package dev.vectordb.server.service;

import dev.vectordb.DurableCollection;
import dev.vectordb.Hit;
import dev.vectordb.server.dto.SearchMode;
import dev.vectordb.server.dto.SearchRequest;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/**
 * One query mode of a search (ADR-0006). Each {@link SearchMode} has one implementation as a Spring
 * bean, so a new mode is a new constant and a new bean; {@link SearchService} does not change.
 * Implementations are stateless and thread-safe.
 */
public interface ModeSearch {

  /** The mode this implementation serves. */
  SearchMode mode();

  /**
   * Runs the search.
   *
   * @throws ServiceException {@link ErrorCode#INVALID_REQUEST} when the request lacks a field that
   *     the mode needs
   */
  List<Hit> search(
      DurableCollection collection,
      SearchRequest request,
      @Nullable Predicate<Map<String, Object>> filter)
      throws IOException;

  /** The vector of the request, or an error that names the mode. */
  static float[] requireVector(SearchRequest request) {
    float[] v = request.vector();
    if (v == null) {
      throw new ServiceException(
          ErrorCode.INVALID_REQUEST, "mode '" + modeName(request) + "' needs a vector");
    }
    return v;
  }

  /** The text of the request, or an error that names the mode. */
  static String requireText(SearchRequest request) {
    String t = request.text();
    if (t == null || t.isBlank()) {
      throw new ServiceException(
          ErrorCode.INVALID_REQUEST, "mode '" + modeName(request) + "' needs text");
    }
    return t;
  }

  private static String modeName(SearchRequest request) {
    return request.mode().name().toLowerCase(Locale.ROOT);
  }
}
