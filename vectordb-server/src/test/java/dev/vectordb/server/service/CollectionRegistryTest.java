package dev.vectordb.server.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import dev.vectordb.Durability;
import dev.vectordb.Metric;
import dev.vectordb.VectorRecord;
import dev.vectordb.VectorStorage;
import dev.vectordb.server.config.VectordbProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CollectionRegistryTest {

  @TempDir Path dataDir;

  private VectordbProperties properties() {
    return new VectordbProperties(
        dataDir,
        Durability.REQUEST,
        new VectordbProperties.Security(null),
        new VectordbProperties.Limits(1 << 20, 1000, 1000),
        null);
  }

  @Test
  void collectionsAreReopenedAfterARestart() throws Exception {
    CollectionRegistry first = new CollectionRegistry(properties());
    first.create("kept", 2, Metric.DOT, VectorStorage.FLOAT32, Set.of("tag"));
    first.run("kept", c -> c.upsert(List.of(new VectorRecord("a", new float[] {1, 0}))));
    first.destroy();

    Files.createDirectories(dataDir.resolve("Not A Name"));
    CollectionRegistry second = new CollectionRegistry(properties());
    assertEquals(List.of("kept"), second.names(), "invalid directory names are ignored");
    long size = second.call("kept", c -> c.size());
    assertEquals(1L, size);
    Set<String> fields = second.call("kept", c -> c.options().indexedFields());
    assertEquals(Set.of("tag"), fields, "indexed fields are stored with the collection");
    second.delete("kept");
    assertFalse(Files.exists(dataDir.resolve("kept")), "the directory is deleted");
    second.destroy();
  }
}
