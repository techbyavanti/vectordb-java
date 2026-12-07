package dev.vectordb.storage;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Forces directory entries to stable storage. A new file is durable only after its data and the
 * directory entry that names it are both forced (LevelDB, RocksDB, and Lucene do the same).
 *
 * <p>This class is thread-safe.
 */
public final class FileSync {

  private FileSync() {}

  /**
   * Forces the directory {@code dir}, so that files created or deleted in it survive a crash.
   *
   * @throws IOException if the directory cannot be opened or forced
   */
  public static void forceDirectory(Path dir) throws IOException {
    try (FileChannel channel = FileChannel.open(dir, StandardOpenOption.READ)) {
      channel.force(true);
    }
  }
}
