package dev.vectordb.storage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WalTest {

  @TempDir Path dir;

  /** A frame as the visitor saw it. */
  private record Frame(long firstSequence, int count, String payload) {}

  private static byte[] payload(int i) {
    return ("frame-" + i + "-" + "x".repeat(i * 7)).getBytes(StandardCharsets.UTF_8);
  }

  /** Writes {@code n} frames with 2 operations each and returns the file and each frame's end. */
  private Path writeFrames(int n, long[] ends) throws IOException {
    try (WalWriter w = WalWriter.create(dir, 1)) {
      for (int i = 0; i < n; i++) {
        w.append(1 + 2L * i, 2, payload(i));
        ends[i] = w.bytesWritten();
      }
      w.sync();
      return w.file();
    }
  }

  private static List<Frame> replay(Path file, boolean truncate) throws IOException {
    List<Frame> seen = new ArrayList<>();
    WalReader.replay(
        file,
        0,
        truncate,
        (seq, count, p) -> seen.add(new Frame(seq, count, new String(p, StandardCharsets.UTF_8))));
    return seen;
  }

  private static void assertPrefix(List<Frame> seen, int expectedFrames) {
    assertEquals(expectedFrames, seen.size());
    for (int i = 0; i < expectedFrames; i++) {
      assertEquals(1 + 2L * i, seen.get(i).firstSequence());
      assertEquals(2, seen.get(i).count());
      assertEquals(new String(payload(i), StandardCharsets.UTF_8), seen.get(i).payload());
    }
  }

  @Test
  void replayReturnsEveryFrameInOrder() throws IOException {
    Path file = writeFrames(5, new long[5]);
    WalReader.Result r = WalReader.replay(file, 0, false, (s, c, p) -> {});
    assertEquals(5, r.frames());
    assertEquals(10, r.lastSequence());
    assertEquals(Files.size(file), r.validBytes());
    assertEquals(0, r.droppedBytes());
    assertPrefix(replay(file, false), 5);
  }

  @Test
  void fileNameCarriesFirstSequence() throws IOException {
    try (WalWriter w = WalWriter.create(dir, 42)) {
      assertEquals("wal_00000000000000000042.log", w.file().getFileName().toString());
    }
  }

  @Test
  void createRefusesExistingFile() throws IOException {
    WalWriter.create(dir, 1).close();
    assertThrows(FileAlreadyExistsException.class, () -> WalWriter.create(dir, 1));
  }

  @Test
  void writerRejectsSequenceThatDoesNotIncrease() throws IOException {
    try (WalWriter w = WalWriter.create(dir, 1)) {
      w.append(1, 3, payload(0));
      assertEquals(3, w.lastSequence());
      assertThrows(IllegalArgumentException.class, () -> w.append(3, 1, payload(1)));
      assertThrows(IllegalArgumentException.class, () -> w.append(4, 0, payload(1)));
    }
  }

  /**
   * Crash simulation: a crash can stop the file at any byte. Replay must keep whole frames only.
   */
  @Test
  void truncationAtEveryByteKeepsOnlyCompleteFrames() throws IOException {
    int n = 6;
    long[] ends = new long[n];
    Path file = writeFrames(n, ends);
    byte[] full = Files.readAllBytes(file);
    Path cut = dir.resolve("cut.log");
    for (int len = 0; len <= full.length; len++) {
      Files.write(cut, Arrays.copyOf(full, len));
      int complete = 0;
      while (complete < n && ends[complete] <= len) {
        complete++;
      }
      assertPrefix(replay(cut, false), complete);
    }
  }

  /**
   * A filesystem can leave zero bytes after the last write. They are a torn tail, not corruption.
   */
  @Test
  void zeroFilledTailIsDropped() throws IOException {
    long[] ends = new long[3];
    Path file = writeFrames(3, ends);
    Files.write(file, new byte[4096], java.nio.file.StandardOpenOption.APPEND);
    WalReader.Result r = WalReader.replay(file, 0, true, (s, c, p) -> {});
    assertEquals(3, r.frames());
    assertEquals(4096, r.droppedBytes());
    assertEquals(ends[2], Files.size(file), "file truncated to the good prefix");
  }

  @Test
  void tornTailIsTruncatedSoNewFramesAreReadable() throws IOException {
    long[] ends = new long[3];
    Path file = writeFrames(3, ends);
    byte[] full = Files.readAllBytes(file);
    Files.write(file, Arrays.copyOf(full, (int) ends[1] + 10)); // part of frame 3
    WalReader.Result r = WalReader.replay(file, 0, true, (s, c, p) -> {});
    assertEquals(2, r.frames());
    assertEquals(ends[1], Files.size(file));
    assertPrefix(replay(file, false), 2);
  }

  /**
   * Bit-rot simulation: a flipped byte in any frame except the last must stop the open. It must
   * never drop acknowledged frames in silence. A flipped byte in the last frame may also be read as
   * a torn write, which drops only that frame.
   */
  @Test
  void flippedByteNeverDropsEarlierFramesInSilence() throws IOException {
    int n = 4;
    long[] ends = new long[n];
    Path file = writeFrames(n, ends);
    byte[] full = Files.readAllBytes(file);
    Path bad = dir.resolve("bad.log");
    for (int i = 0; i < full.length; i++) {
      byte[] copy = full.clone();
      copy[i] ^= 0x5A;
      Files.write(bad, copy);
      boolean inLastFrame = i >= ends[n - 2];
      try {
        List<Frame> seen = replay(bad, false);
        assertTrue(inLastFrame, "byte " + i + ": corruption before the last frame was accepted");
        assertPrefix(seen, n - 1);
      } catch (WalCorruptedException e) {
        assertTrue(e.offset() <= i, "reported offset is at or before the flipped byte");
      }
    }
  }

  /**
   * Point-in-time recovery: after a crash in "per interval" mode, any page after the last force can
   * be lost. Replay keeps exactly the frames before the first bad one, drops the rest of the file,
   * and never throws.
   */
  @Test
  void pointInTimeKeepsTheFramesBeforeAnyBadByte() throws IOException {
    int n = 4;
    long[] ends = new long[n];
    Path file = writeFrames(n, ends);
    byte[] full = Files.readAllBytes(file);
    Path bad = dir.resolve("bad.log");
    for (int i = 0; i < full.length; i++) {
      byte[] copy = full.clone();
      copy[i] ^= 0x5A;
      Files.write(bad, copy);
      int frame = 0;
      while (i >= ends[frame]) {
        frame++;
      }
      List<Frame> seen = new ArrayList<>();
      WalReader.Result r =
          WalReader.replay(
              bad,
              0,
              true,
              WalReader.Recovery.POINT_IN_TIME,
              (seq, c, p) -> seen.add(new Frame(seq, c, new String(p, StandardCharsets.UTF_8))));
      assertPrefix(seen, frame);
      long goodEnd = frame == 0 ? 0 : ends[frame - 1];
      assertEquals(goodEnd, Files.size(bad), "byte " + i + ": file truncated before the bad frame");
      assertEquals(full.length - goodEnd, r.droppedBytes());
    }
  }

  /**
   * A corrupt length in a middle frame must not look like a torn tail. This is the case that the
   * header checksum exists for.
   */
  @Test
  void corruptLengthInMiddleFrameFailsTheOpen() throws IOException {
    long[] ends = new long[3];
    Path file = writeFrames(3, ends);
    byte[] full = Files.readAllBytes(file);
    ByteBuffer.wrap(full).order(ByteOrder.LITTLE_ENDIAN).putInt((int) ends[0] + 4, 1_000_000);
    Files.write(file, full);
    WalCorruptedException e = assertThrows(WalCorruptedException.class, () -> replay(file, false));
    assertEquals(ends[0], e.offset());
  }

  @Test
  void sequenceAtOrBelowStartFailsTheOpen() throws IOException {
    Path file = writeFrames(2, new long[2]);
    assertThrows(
        WalCorruptedException.class, () -> WalReader.replay(file, 1, false, (s, c, p) -> {}));
  }

  @Test
  void emptyFileReplaysNothing() throws IOException {
    Path file;
    try (WalWriter w = WalWriter.create(dir, 7)) {
      file = w.file();
    }
    WalReader.Result r = WalReader.replay(file, 6, false, (s, c, p) -> {});
    assertEquals(0, r.frames());
    assertEquals(6, r.lastSequence());
  }

  @Test
  void payloadBytesSurviveUnchanged() throws IOException {
    byte[] data = new byte[100_000];
    new java.util.Random(1).nextBytes(data);
    try (WalWriter w = WalWriter.create(dir, 1)) {
      w.append(1, 1, data);
    }
    List<byte[]> seen = new ArrayList<>();
    WalReader.replay(dir.resolve(WalFormat.fileName(1)), 0, false, (s, c, p) -> seen.add(p));
    assertArrayEquals(data, seen.get(0));
  }
}
