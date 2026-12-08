package dev.vectordb;

/**
 * Vector storage of the segments (ADR-0005). The memtable always holds float32.
 *
 * <p>Immutable and thread-safe.
 */
public enum VectorStorage {
  /** Float32 vectors only; search scans them. */
  FLOAT32,
  /** Int8 codes and float32 vectors; search scans the codes, then reranks with float32. */
  INT8
}
