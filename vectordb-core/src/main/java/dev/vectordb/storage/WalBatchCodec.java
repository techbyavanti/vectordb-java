package dev.vectordb.storage;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Encodes a batch of {@link WalOperation}s as a WAL frame payload, and decodes it.
 *
 * <p>Payload layout (big-endian, from {@link DataOutputStream}): operation count, then each
 * operation. Metadata uses {@link MetadataCodec}, which keeps value types.
 *
 * <p>This class is thread-safe.
 */
public final class WalBatchCodec {

  private static final byte OP_UPSERT = 1;
  private static final byte OP_DELETE = 2;

  private WalBatchCodec() {}

  /**
   * Encodes {@code operations}.
   *
   * @throws IllegalArgumentException if the list is empty, or a metadata value has an unsupported
   *     type, or nesting is deeper than 32 levels
   */
  public static byte[] encode(List<? extends WalOperation> operations) {
    if (operations.isEmpty()) {
      throw new IllegalArgumentException("operations must not be empty");
    }
    ByteArrayOutputStream bytes = new ByteArrayOutputStream(256 * operations.size());
    try (DataOutputStream out = new DataOutputStream(bytes)) {
      out.writeInt(operations.size());
      for (WalOperation op : operations) {
        switch (op) {
          case WalOperation.Upsert u -> {
            out.writeByte(OP_UPSERT);
            MetadataCodec.writeString(out, u.id());
            writeVector(out, u.vector());
            MetadataCodec.writeMap(out, u.metadata(), 0);
            String text = u.text();
            out.writeBoolean(text != null);
            if (text != null) {
              MetadataCodec.writeString(out, text);
            }
          }
          case WalOperation.Delete d -> {
            out.writeByte(OP_DELETE);
            MetadataCodec.writeString(out, d.id());
          }
        }
      }
    } catch (IOException e) {
      throw new UncheckedIOException("in-memory write failed", e); // ByteArrayOutputStream
    }
    return bytes.toByteArray();
  }

  /**
   * Decodes a payload written by {@link #encode}.
   *
   * @param expectedCount operation count from the frame header
   * @throws IOException if the payload is malformed or its count differs from {@code expectedCount}
   */
  public static List<WalOperation> decode(byte[] payload, int expectedCount) throws IOException {
    DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload));
    int count = in.readInt();
    if (count != expectedCount) {
      throw new IOException("payload has " + count + " operations, header has " + expectedCount);
    }
    List<WalOperation> ops = new ArrayList<>(count);
    for (int i = 0; i < count; i++) {
      byte kind = in.readByte();
      ops.add(
          switch (kind) {
            case OP_UPSERT -> {
              String id = MetadataCodec.readString(in);
              float[] vector = readVector(in);
              Map<String, Object> metadata = MetadataCodec.readMap(in, 0);
              String text = in.readBoolean() ? MetadataCodec.readString(in) : null;
              yield new WalOperation.Upsert(id, vector, metadata, text);
            }
            case OP_DELETE -> new WalOperation.Delete(MetadataCodec.readString(in));
            default -> throw new IOException("unknown operation type " + kind);
          });
    }
    if (in.available() > 0) {
      throw new IOException(in.available() + " trailing bytes after the last operation");
    }
    return ops;
  }

  private static void writeVector(DataOutputStream out, float[] v) throws IOException {
    ByteBuffer buf = ByteBuffer.allocate(v.length * Float.BYTES).order(ByteOrder.BIG_ENDIAN);
    buf.asFloatBuffer().put(v);
    out.writeInt(v.length);
    out.write(buf.array());
  }

  private static float[] readVector(DataInputStream in) throws IOException {
    int dim = MetadataCodec.readLength(in);
    byte[] b = new byte[Math.multiplyExact(dim, Float.BYTES)];
    in.readFully(b);
    float[] v = new float[dim];
    ByteBuffer.wrap(b).order(ByteOrder.BIG_ENDIAN).asFloatBuffer().get(v);
    return v;
  }
}
