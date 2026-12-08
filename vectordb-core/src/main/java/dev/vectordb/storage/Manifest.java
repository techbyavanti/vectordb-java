package dev.vectordb.storage;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The committed state of a collection's files (ADR-0001 decision 7): the live segments, the live
 * deleted-rows generation of each, the last flushed sequence number, and the next free segment ID.
 *
 * <p>The manifest lives in {@code collection.db}, next to the records table. {@link
 * RecordStore#commit} changes it in one SQLite transaction, together with the record locations.
 * That transaction is the only commit point for a flush or a compaction. Lucene's {@code
 * segments_N} file and LevelDB's {@code MANIFEST} log have the same role.
 *
 * <p>Instances are immutable and thread-safe.
 *
 * @param generation number of commits so far; 0 for a new collection
 * @param flushedSequence every operation at or below this sequence number is in a segment (or was
 *     deleted); WAL replay starts above it
 * @param nextSegmentId the lowest segment ID that no commit has used
 * @param segments the live segments, in ascending ID order
 */
public record Manifest(
    long generation, long flushedSequence, long nextSegmentId, List<SegmentEntry> segments) {

  /**
   * One live segment.
   *
   * @param deleteGeneration the live {@link DeletedRows} generation; 0 means no file and no deleted
   *     rows
   * @param deletedRows number of deleted rows in that generation
   */
  public record SegmentEntry(long id, int rows, long deleteGeneration, int deletedRows) {
    public SegmentEntry {
      if (id < 1 || rows < 0 || deleteGeneration < 0 || deletedRows < 0 || deletedRows > rows) {
        throw new IllegalArgumentException("invalid segment entry " + id);
      }
      if (deleteGeneration == 0 && deletedRows != 0) {
        throw new IllegalArgumentException("deleted rows without a generation, segment " + id);
      }
    }
  }

  /** A new deleted-rows generation for an existing segment. */
  public record DeleteGeneration(long segment, long generation, int deletedRows) {
    public DeleteGeneration {
      if (generation < 1 || deletedRows < 0) {
        throw new IllegalArgumentException("invalid delete generation for segment " + segment);
      }
    }
  }

  /** The new location of the record version {@code (id, sequence)}. */
  public record RecordLocation(String id, long sequence, long segment, int row) {
    public RecordLocation {
      Objects.requireNonNull(id, "id");
      if (row < 0) {
        throw new IllegalArgumentException("row < 0 for id " + id);
      }
    }
  }

  /**
   * A record row that a compaction copied: the record moves from its input row to its new row, but
   * only when the records table still points to that input row (ADR-0001 decision 10). A record
   * that was written again while the merge ran keeps its newer location.
   */
  public record RecordMove(String id, long fromSegment, int fromRow, long toSegment, int toRow) {
    public RecordMove {
      Objects.requireNonNull(id, "id");
      if (fromRow < 0 || toRow < 0) {
        throw new IllegalArgumentException("row < 0 for id " + id);
      }
    }
  }

  /**
   * One flush or compaction. All parts are applied in one transaction, or none.
   *
   * <p>A location applies only when the record table still holds that version of the record, and a
   * move only when the record still points to the copied input row. A newer upsert or a delete
   * after the flush or the merge started keeps its own state.
   *
   * @param addedSegments new segments; their files and the directory are already forced
   * @param removedSegments segments that a compaction replaced
   * @param deleteGenerations new deleted-rows generations for segments that stay
   * @param locations the record versions that now live in a segment (a flush)
   * @param moves records that a compaction copied from a removed segment to a new one
   * @param flushedSequence the new flushed sequence number; a lower value does not change it
   */
  public record Commit(
      List<SegmentEntry> addedSegments,
      List<Long> removedSegments,
      List<DeleteGeneration> deleteGenerations,
      List<RecordLocation> locations,
      List<RecordMove> moves,
      long flushedSequence) {
    public Commit {
      addedSegments = List.copyOf(addedSegments);
      removedSegments = List.copyOf(removedSegments);
      deleteGenerations = List.copyOf(deleteGenerations);
      locations = List.copyOf(locations);
      moves = List.copyOf(moves);
      if (flushedSequence < 0) {
        throw new IllegalArgumentException("flushedSequence < 0");
      }
    }

    /** A commit without record moves. */
    public Commit(
        List<SegmentEntry> addedSegments,
        List<Long> removedSegments,
        List<DeleteGeneration> deleteGenerations,
        List<RecordLocation> locations,
        long flushedSequence) {
      this(
          addedSegments, removedSegments, deleteGenerations, locations, List.of(), flushedSequence);
    }
  }

  private static final Pattern DATA_FILE = Pattern.compile("seg_[0-9]+\\.(seg|del_[0-9]+)");

  public Manifest {
    segments = List.copyOf(segments);
  }

  /** True for a segment or deleted-rows file name, which a manifest may list. */
  public static boolean isDataFile(String fileName) {
    return DATA_FILE.matcher(fileName).matches();
  }

  /** The entry of segment {@code id}, or empty when it is not live. */
  public Optional<SegmentEntry> segment(long id) {
    for (SegmentEntry s : segments) {
      if (s.id() == id) {
        return Optional.of(s);
      }
    }
    return Optional.empty();
  }

  /**
   * Names of the segment and deleted-rows files that this manifest uses. Recovery deletes every
   * other segment or deleted-rows file in the directory.
   */
  public Set<String> fileNames() {
    Set<String> names = new HashSet<>();
    for (SegmentEntry s : segments) {
      names.add(SegmentFormat.fileName(s.id()));
      if (s.deleteGeneration() > 0) {
        names.add(DeletedRows.fileName(s.id(), s.deleteGeneration()));
      }
    }
    return names;
  }
}
