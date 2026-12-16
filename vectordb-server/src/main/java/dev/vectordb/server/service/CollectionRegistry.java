package dev.vectordb.server.service;

import dev.vectordb.CollectionOptions;
import dev.vectordb.DurableCollection;
import dev.vectordb.Metric;
import dev.vectordb.VectorStorage;
import dev.vectordb.server.config.VectordbProperties;
import dev.vectordb.server.dto.CollectionNames;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

/**
 * The open collections of the data directory (ADR-0009). Opens every collection found at start,
 * creates and deletes collections, and flushes and closes them all at shutdown. Calls into a
 * collection go through {@link #call}, which turns core errors into {@link ServiceException}s.
 *
 * <p>Thread-safe. Lookups do not lock; create and delete take one lock, because they change the
 * data directory.
 */
@Component
public class CollectionRegistry implements DisposableBean {

  private static final Logger log = LoggerFactory.getLogger(CollectionRegistry.class);

  /** A call on one open collection, with a result. */
  @FunctionalInterface
  public interface CollectionCall<T> {
    T apply(DurableCollection collection) throws IOException;
  }

  /** An action on one open collection, without a result. */
  @FunctionalInterface
  public interface CollectionAction {
    void apply(DurableCollection collection) throws IOException;
  }

  private final Path dataDir;
  private final CollectionOptions options;
  private final Map<String, DurableCollection> open = new ConcurrentHashMap<>();
  private final Object lifecycle = new Object();

  public CollectionRegistry(VectordbProperties properties) throws IOException {
    this.dataDir = properties.dataDir();
    this.options =
        CollectionOptions.defaults()
            .withDurability(properties.durability(), CollectionOptions.DEFAULT_SYNC_INTERVAL);
    Files.createDirectories(dataDir);
    try (DirectoryStream<Path> dirs = Files.newDirectoryStream(dataDir, Files::isDirectory)) {
      for (Path dir : dirs) {
        String name = dir.getFileName().toString();
        if (CollectionNames.isValid(name)) {
          open.put(name, DurableCollection.openExisting(dir, options));
        } else {
          log.warn("ignoring directory {}: not a collection name", dir);
        }
      }
    }
    log.info("opened {} collections in {}", open.size(), dataDir);
  }

  /** The names of the open collections, sorted. */
  public List<String> names() {
    return open.keySet().stream().sorted().toList();
  }

  /**
   * Runs {@code call} on the collection {@code name}.
   *
   * @throws ServiceException {@link ErrorCode#COLLECTION_NOT_FOUND} when there is no such
   *     collection; {@link ErrorCode#INVALID_REQUEST} when the core rejects an argument; {@link
   *     ErrorCode#COLLECTION_UNAVAILABLE} when the collection was closed (deleted, or failed)
   */
  public <T> T call(String name, CollectionCall<T> call) throws IOException {
    DurableCollection c = open.get(name);
    if (c == null) {
      throw notFound(name);
    }
    try {
      return call.apply(c);
    } catch (IllegalArgumentException e) {
      throw new ServiceException(
          ErrorCode.INVALID_REQUEST,
          Objects.requireNonNullElse(e.getMessage(), "invalid argument"),
          e);
    } catch (IllegalStateException e) {
      throw new ServiceException(
          ErrorCode.COLLECTION_UNAVAILABLE, "collection '" + name + "' is not available", e);
    }
  }

  /** As {@link #call}, for an action without a result. */
  public void run(String name, CollectionAction action) throws IOException {
    call(
        name,
        c -> {
          action.apply(c);
          return Boolean.TRUE;
        });
  }

  /**
   * Creates the collection {@code name}.
   *
   * @throws ServiceException {@link ErrorCode#COLLECTION_EXISTS} when it exists
   */
  public void create(
      String name, int dim, Metric metric, VectorStorage storage, Set<String> indexedFields)
      throws IOException {
    checkName(name);
    synchronized (lifecycle) {
      Path dir = dataDir.resolve(name);
      if (open.containsKey(name) || Files.exists(dir)) {
        throw new ServiceException(ErrorCode.COLLECTION_EXISTS, "collection '" + name + "' exists");
      }
      CollectionOptions o =
          options.withStorage(storage, options.oversample()).withIndexedFields(indexedFields);
      open.put(name, DurableCollection.open(dir, dim, metric, o));
    }
  }

  /**
   * Closes the collection {@code name} and deletes its directory. Requests in progress on it fail
   * with {@link ErrorCode#COLLECTION_UNAVAILABLE}.
   */
  public void delete(String name) throws IOException {
    synchronized (lifecycle) {
      DurableCollection c = open.remove(name);
      if (c == null) {
        throw notFound(name);
      }
      c.close();
      deleteTree(c.directory());
    }
  }

  /** Flushes and closes every collection (graceful shutdown, ADR-0009). */
  @Override
  public void destroy() {
    synchronized (lifecycle) {
      Map<String, DurableCollection> sorted = new TreeMap<>(open);
      open.clear();
      sorted.forEach((name, c) -> {
        try (c) {
          c.flush();
        } catch (IOException | RuntimeException e) {
          log.error("collection {}: flush or close at shutdown failed", name, e);
        }
      });
    }
  }

  private static void checkName(String name) {
    if (!CollectionNames.isValid(name)) {
      throw new ServiceException(
          ErrorCode.INVALID_REQUEST, "collection name must match " + CollectionNames.PATTERN);
    }
  }

  private static ServiceException notFound(String name) {
    return new ServiceException(
        ErrorCode.COLLECTION_NOT_FOUND, "collection '" + name + "' does not exist");
  }

  private static void deleteTree(Path dir) throws IOException {
    try (Stream<Path> files = Files.walk(dir)) {
      files.sorted(Comparator.reverseOrder()).forEach(CollectionRegistry::deleteFile);
    } catch (UncheckedIOException e) {
      throw e.getCause();
    }
  }

  private static void deleteFile(Path p) {
    try {
      Files.delete(p);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
