package dev.vectordb.server.api;

import dev.vectordb.server.dto.SearchRequest;
import dev.vectordb.server.dto.SearchResponse;
import dev.vectordb.server.service.SearchService;
import jakarta.validation.Valid;
import java.io.IOException;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Vector, keyword, and hybrid search (ADR-0006, ADR-0009). */
@RestController
public class SearchController {

  private final SearchService search;

  public SearchController(SearchService search) {
    this.search = search;
  }

  @PostMapping("/v1/collections/{name}/search")
  public SearchResponse search(@PathVariable String name, @Valid @RequestBody SearchRequest request)
      throws IOException {
    return search.search(name, request);
  }
}
