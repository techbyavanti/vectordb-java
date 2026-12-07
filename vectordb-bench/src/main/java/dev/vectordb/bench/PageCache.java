package dev.vectordb.bench;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.channels.FileChannel;
import java.nio.file.Path;

/**
 * Drops a file's pages from the OS page cache, and reports how much of a file is in it, through
 * {@code msync(MS_INVALIDATE)} and {@code mincore} (FFM API). Needs no root access.
 *
 * <p>On macOS, {@code MS_INVALIDATE} drops the cached pages of the file. On Linux it does not, so
 * {@link #evict} checks the result and throws when pages stay in memory: a "cold" benchmark never
 * runs warm in silence.
 */
final class PageCache {

  private static final int MS_INVALIDATE = 0x2; // same value on macOS and Linux
  private static final Linker LINKER = Linker.nativeLinker();
  private static final MethodHandle MINCORE =
      downcall(
          "mincore",
          FunctionDescriptor.of(
              ValueLayout.JAVA_INT,
              ValueLayout.ADDRESS,
              ValueLayout.JAVA_LONG,
              ValueLayout.ADDRESS));
  private static final MethodHandle MSYNC =
      downcall(
          "msync",
          FunctionDescriptor.of(
              ValueLayout.JAVA_INT,
              ValueLayout.ADDRESS,
              ValueLayout.JAVA_LONG,
              ValueLayout.JAVA_INT));
  private static final MethodHandle PAGE_SIZE =
      downcall("getpagesize", FunctionDescriptor.of(ValueLayout.JAVA_INT));

  private PageCache() {}

  // Restricted FFM call: the benchmark JVM runs with --enable-native-access=ALL-UNNAMED.
  @SuppressWarnings("restricted")
  private static MethodHandle downcall(String name, FunctionDescriptor fd) {
    return LINKER.downcallHandle(
        LINKER
            .defaultLookup()
            .find(name)
            .orElseThrow(() -> new UnsupportedOperationException(name)),
        fd);
  }

  /**
   * Drops the cached pages of {@code file}.
   *
   * @throws IOException if the call fails, or if any page is still in memory after it
   */
  static void evict(Path file) throws IOException {
    try (Arena arena = Arena.ofConfined();
        FileChannel ch = FileChannel.open(file)) {
      MemorySegment m = ch.map(FileChannel.MapMode.READ_ONLY, 0, ch.size(), arena);
      int rc = (int) MSYNC.invokeExact(m, m.byteSize(), MS_INVALIDATE);
      if (rc != 0) {
        throw new IOException("msync(MS_INVALIDATE) failed for " + file);
      }
      long left = residentBytes(m, arena);
      if (left > 0) {
        throw new IOException(
            left + " bytes of " + file + " are still cached; eviction is not supported here");
      }
    } catch (IOException | RuntimeException | Error e) {
      throw e;
    } catch (Throwable t) {
      throw new IOException(t);
    }
  }

  /** Bytes of {@code file} that are in the page cache, rounded to whole pages. */
  static long residentBytes(Path file) throws IOException {
    try (Arena arena = Arena.ofConfined();
        FileChannel ch = FileChannel.open(file)) {
      return residentBytes(ch.map(FileChannel.MapMode.READ_ONLY, 0, ch.size(), arena), arena);
    }
  }

  private static long residentBytes(MemorySegment m, Arena arena) throws IOException {
    try {
      int page = (int) PAGE_SIZE.invokeExact();
      long pages = (m.byteSize() + page - 1) / page;
      MemorySegment vec = arena.allocate(pages);
      int rc = (int) MINCORE.invokeExact(m, m.byteSize(), vec);
      if (rc != 0) {
        throw new IOException("mincore failed");
      }
      long resident = 0;
      for (long i = 0; i < pages; i++) {
        if ((vec.get(ValueLayout.JAVA_BYTE, i) & 1) != 0) {
          resident++;
        }
      }
      return Math.min(m.byteSize(), resident * page);
    } catch (IOException | RuntimeException | Error e) {
      throw e;
    } catch (Throwable t) {
      throw new IOException(t);
    }
  }
}
