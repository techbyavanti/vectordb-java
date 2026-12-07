package dev.vectordb.storage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class WalBatchCodecTest {

  @Test
  void upsertAndDeleteRoundTrip() throws IOException {
    Map<String, Object> meta = new LinkedHashMap<>();
    meta.put("year", 2020);
    meta.put("views", 9_000_000_000L);
    meta.put("score", 0.5f);
    meta.put("price", 9.99);
    meta.put("lang", "en");
    meta.put("draft", false);
    meta.put("tags", List.of("a", 1, List.of(true)));
    meta.put("author", Map.of("name", "x"));
    List<WalOperation> ops =
        List.of(
            new WalOperation.Upsert("doc-1", new float[] {1f, -2.5f, Float.MIN_VALUE}, meta, "hi"),
            new WalOperation.Upsert("doc-2", new float[0], Map.of(), null),
            new WalOperation.Delete("doc-3"));

    List<WalOperation> back = WalBatchCodec.decode(WalBatchCodec.encode(ops), 3);

    WalOperation.Upsert u = assertInstanceOf(WalOperation.Upsert.class, back.get(0));
    assertEquals("doc-1", u.id());
    assertArrayEquals(new float[] {1f, -2.5f, Float.MIN_VALUE}, u.vector());
    assertEquals(meta, u.metadata());
    assertEquals(List.copyOf(meta.keySet()), List.copyOf(u.metadata().keySet()), "key order kept");
    assertEquals("hi", u.text());
    WalOperation.Upsert u2 = assertInstanceOf(WalOperation.Upsert.class, back.get(1));
    assertNull(u2.text());
    assertEquals(0, u2.vector().length);
    assertEquals(new WalOperation.Delete("doc-3"), back.get(2));
  }

  /** Filters use Objects.equals, so Integer 2020 and Long 2020 must not change type. */
  @Test
  void numericTypesArePreserved() throws IOException {
    Map<String, Object> meta = Map.of("i", 1, "l", 1L, "f", 1f, "d", 1d);
    WalOperation.Upsert u =
        (WalOperation.Upsert)
            WalBatchCodec.decode(
                    WalBatchCodec.encode(
                        List.of(new WalOperation.Upsert("a", new float[1], meta, null))),
                    1)
                .get(0);
    assertInstanceOf(Integer.class, u.metadata().get("i"));
    assertInstanceOf(Long.class, u.metadata().get("l"));
    assertInstanceOf(Float.class, u.metadata().get("f"));
    assertInstanceOf(Double.class, u.metadata().get("d"));
  }

  @Test
  void unsupportedMetadataTypeIsRejectedBeforeTheWrite() {
    List<WalOperation> ops =
        List.of(
            new WalOperation.Upsert(
                "a", new float[1], Map.of("when", java.time.Instant.EPOCH), null));
    assertThrows(IllegalArgumentException.class, () -> WalBatchCodec.encode(ops));
  }

  @Test
  void emptyBatchIsRejected() {
    assertThrows(IllegalArgumentException.class, () -> WalBatchCodec.encode(List.of()));
  }

  @Test
  void countMismatchIsReported() {
    byte[] p = WalBatchCodec.encode(List.of(new WalOperation.Delete("a")));
    assertThrows(IOException.class, () -> WalBatchCodec.decode(p, 2));
  }

  @Test
  void truncatedPayloadIsReported() {
    byte[] p =
        WalBatchCodec.encode(
            List.of(new WalOperation.Upsert("a", new float[8], Map.of("k", "v"), "t")));
    for (int len = 0; len < p.length; len++) {
      byte[] cut = Arrays.copyOf(p, len);
      assertThrows(IOException.class, () -> WalBatchCodec.decode(cut, 1), "length " + len);
    }
  }
}
