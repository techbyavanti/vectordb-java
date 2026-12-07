/**
 * Storage engine internals: write-ahead log, segments, and manifest (ADR-0001).
 *
 * <p>These types are internal to the database. They are public only so that {@code dev.vectordb}
 * can use them. Applications must not depend on them.
 *
 * <p>Code in this package is null-marked: types are non-null unless annotated {@code @Nullable}.
 */
@NullMarked
package dev.vectordb.storage;

import org.jspecify.annotations.NullMarked;
