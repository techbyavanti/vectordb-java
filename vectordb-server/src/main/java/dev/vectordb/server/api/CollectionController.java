package dev.vectordb.server.api;

import dev.vectordb.server.dto.CollectionListResponse;
import dev.vectordb.server.dto.CollectionNames;
import dev.vectordb.server.dto.CollectionResponse;
import dev.vectordb.server.dto.CompactResponse;
import dev.vectordb.server.dto.CreateCollectionRequest;
import dev.vectordb.server.service.CollectionService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Collections and their maintenance (ADR-0009). */
@RestController
@RequestMapping("/v1/collections")
public class CollectionController {

  private final CollectionService collections;

  public CollectionController(CollectionService collections) {
    this.collections = collections;
  }

  @GetMapping
  public CollectionListResponse list() throws IOException {
    return collections.list();
  }

  @PutMapping("/{name}")
  @ResponseStatus(HttpStatus.CREATED)
  public CollectionResponse create(
      @PathVariable @Pattern(regexp = CollectionNames.PATTERN) String name,
      @Valid @RequestBody CreateCollectionRequest request)
      throws IOException {
    return collections.create(name, request);
  }

  @GetMapping("/{name}")
  public CollectionResponse describe(@PathVariable String name) throws IOException {
    return collections.describe(name);
  }

  @DeleteMapping("/{name}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void delete(@PathVariable String name) throws IOException {
    collections.delete(name);
  }

  @PostMapping("/{name}/flush")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void flush(@PathVariable String name) throws IOException {
    collections.flush(name);
  }

  @PostMapping("/{name}/compact")
  public CompactResponse compact(@PathVariable String name) throws IOException {
    return collections.compact(name);
  }
}
