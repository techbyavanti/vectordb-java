package dev.vectordb.storage;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Binary encoding of record metadata, used by the WAL and the records table.
 *
 * <p>Values keep their Java type ({@code Integer} stays {@code Integer}), so that filters give the
 * same result before and after recovery. Supported values: {@code Boolean}, {@code Integer}, {@code
 * Long}, {@code Float}, {@code Double}, {@code String}, and {@code List} or {@code Map} of these,
 * nested at most 32 levels. Map keys are strings, and key order is kept.
 *
 * <p>This class is thread-safe.
 */
public final class MetadataCodec {

  private static final byte T_FALSE = 0;
  private static final byte T_TRUE = 1;
  private static final byte T_INT = 2;
  private static final byte T_LONG = 3;
  private static final byte T_FLOAT = 4;
  private static final byte T_DOUBLE = 5;
  private static final byte T_STRING = 6;
  private static final byte T_LIST = 7;
  private static final byte T_MAP = 8;

  private static final int MAX_DEPTH = 32;

  private MetadataCodec() {}

  /**
   * Encodes {@code metadata}.
   *
   * @throws IllegalArgumentException if a value has an unsupported type or nesting is too deep
   */
  public static byte[] encode(Map<String, Object> metadata) {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream(64);
    try (DataOutputStream out = new DataOutputStream(bytes)) {
      writeMap(out, metadata, 0);
    } catch (IOException e) {
      throw new UncheckedIOException("in-memory write failed", e); // ByteArrayOutputStream
    }
    return bytes.toByteArray();
  }

  /**
   * Decodes bytes written by {@link #encode}. The result is unmodifiable.
   *
   * @throws IOException if the bytes are malformed
   */
  public static Map<String, Object> decode(byte[] bytes) throws IOException {
    DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
    Map<String, Object> map = readMap(in, 0);
    if (in.available() > 0) {
      throw new IOException(in.available() + " trailing bytes after the metadata");
    }
    return map;
  }

  static void writeString(DataOutputStream out, String s) throws IOException {
    byte[] b = s.getBytes(StandardCharsets.UTF_8);
    out.writeInt(b.length);
    out.write(b);
  }

  static String readString(DataInputStream in) throws IOException {
    byte[] b = new byte[readLength(in)];
    in.readFully(b);
    return new String(b, StandardCharsets.UTF_8);
  }

  static void writeMap(DataOutputStream out, Map<?, ?> map, int depth) throws IOException {
    checkDepth(depth);
    out.writeInt(map.size());
    for (Map.Entry<?, ?> e : map.entrySet()) {
      if (!(e.getKey() instanceof String key)) {
        throw new IllegalArgumentException("metadata keys must be strings: " + e.getKey());
      }
      writeString(out, key);
      writeValue(out, e.getValue(), depth + 1);
    }
  }

  static Map<String, Object> readMap(DataInputStream in, int depth) throws IOException {
    if (depth > MAX_DEPTH) {
      throw new IOException("metadata nested deeper than " + MAX_DEPTH);
    }
    int n = readLength(in);
    Map<String, Object> map = new LinkedHashMap<>();
    for (int i = 0; i < n; i++) {
      String key = readString(in);
      map.put(key, readValue(in, depth + 1));
    }
    return Collections.unmodifiableMap(map);
  }

  private static void writeValue(DataOutputStream out, @Nullable Object value, int depth)
      throws IOException {
    switch (value) {
      case Boolean b -> out.writeByte(b ? T_TRUE : T_FALSE);
      case Integer i -> {
        out.writeByte(T_INT);
        out.writeInt(i);
      }
      case Long l -> {
        out.writeByte(T_LONG);
        out.writeLong(l);
      }
      case Float f -> {
        out.writeByte(T_FLOAT);
        out.writeFloat(f);
      }
      case Double d -> {
        out.writeByte(T_DOUBLE);
        out.writeDouble(d);
      }
      case String s -> {
        out.writeByte(T_STRING);
        writeString(out, s);
      }
      case List<?> list -> {
        checkDepth(depth);
        out.writeByte(T_LIST);
        out.writeInt(list.size());
        for (Object item : list) {
          writeValue(out, item, depth + 1);
        }
      }
      case Map<?, ?> map -> {
        out.writeByte(T_MAP);
        writeMap(out, map, depth);
      }
      case null ->
          throw new IllegalArgumentException("metadata values must not be null"); // Map.of rule
      default ->
          throw new IllegalArgumentException(
              "unsupported metadata value type: " + value.getClass().getName());
    }
  }

  private static Object readValue(DataInputStream in, int depth) throws IOException {
    byte tag = in.readByte();
    return switch (tag) {
      case T_FALSE -> false;
      case T_TRUE -> true;
      case T_INT -> in.readInt();
      case T_LONG -> in.readLong();
      case T_FLOAT -> in.readFloat();
      case T_DOUBLE -> in.readDouble();
      case T_STRING -> readString(in);
      case T_LIST -> {
        if (depth > MAX_DEPTH) {
          throw new IOException("metadata nested deeper than " + MAX_DEPTH);
        }
        int n = readLength(in);
        List<Object> list = new ArrayList<>(Math.min(n, 1024));
        for (int i = 0; i < n; i++) {
          list.add(readValue(in, depth + 1));
        }
        yield Collections.unmodifiableList(list);
      }
      case T_MAP -> readMap(in, depth);
      default -> throw new IOException("unknown metadata value type " + tag);
    };
  }

  static int readLength(DataInputStream in) throws IOException {
    int n = in.readInt();
    if (n < 0 || n > in.available()) {
      throw new EOFException("length " + n + " is negative or past the end of the payload");
    }
    return n;
  }

  private static void checkDepth(int depth) {
    if (depth > MAX_DEPTH) {
      throw new IllegalArgumentException("metadata nested deeper than " + MAX_DEPTH);
    }
  }
}
