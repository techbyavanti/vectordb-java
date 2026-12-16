package dev.vectordb.server.service;

import dev.vectordb.DurableCollection;
import dev.vectordb.Metric;
import dev.vectordb.VectorStorage;
import dev.vectordb.server.dto.CollectionListResponse;
import dev.vectordb.server.dto.CollectionResponse;
import dev.vectordb.server.dto.CompactResponse;
import dev.vectordb.server.dto.CreateCollectionRequest;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Service;

/** Collection lifecycle and maintenance (ADR-0009). Thread-safe. */
@Service
public class CollectionService {

  private final CollectionRegistry registry;

  public CollectionService(CollectionRegistry registry) {
    this.registry = registry;
  }

  /** All collections, sorted by name. A collection deleted during the call is left out. */
  public CollectionListResponse list() throws IOException {
    List<CollectionResponse> all = new ArrayList<>();
    for (String name : registry.names()) {
      try {
        all.add(describe(name));
      } catch (ServiceException e) {
        if (e.errorCode() != ErrorCode.COLLECTION_NOT_FOUND) {
          throw e;
        }
      }
    }
    return new CollectionListResponse(all);
  }

  /** Creates a collection and returns it. */
  public CollectionResponse create(String name, CreateCollectionRequest request)
      throws IOException {
    VectorStorage storage =
        request.storage() == null
            ? VectorStorage.FLOAT32
            : VectorStorage.valueOf(request.storage().toUpperCase(Locale.ROOT));
    registry.create(
        name, request.dim(), Metric.parse(request.metric()), storage, request.indexedFieldSet());
    return describe(name);
  }

  /** The settings and record count of a collection. */
  public CollectionResponse describe(String name) throws IOException {
    return registry.call(name, c -> toResponse(name, c));
  }

  public void delete(String name) throws IOException {
    registry.delete(name);
  }

  /** Writes the memtable of a collection to a segment. */
  public void flush(String name) throws IOException {
    registry.run(name, DurableCollection::flush);
  }

  /** Runs the compactions that are due. */
  public CompactResponse compact(String name) throws IOException {
    return new CompactResponse(registry.call(name, DurableCollection::compact));
  }

  private static CollectionResponse toResponse(String name, DurableCollection c)
      throws IOException {
    return new CollectionResponse(
        name,
        c.dim(),
        c.metric().name().toLowerCase(Locale.ROOT),
        c.options().storage().name().toLowerCase(Locale.ROOT),
        c.size(),
        List.copyOf(c.options().indexedFields()));
  }
}
