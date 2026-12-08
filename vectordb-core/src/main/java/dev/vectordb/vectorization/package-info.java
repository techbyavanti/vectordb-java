/**
 * Scoring loops for float32 and int8 vectors (ADR-0010): a scalar version for every JVM, and a
 * Vector API version that is used when the JVM can read the module {@code jdk.incubator.vector}.
 *
 * <p>These types are internal to the database. They are public only so that the other core packages
 * and the benchmarks can use them. Applications must not depend on them.
 *
 * <p>Code in this package is null-marked: types are non-null unless annotated {@code @Nullable}.
 */
@NullMarked
package dev.vectordb.vectorization;

import org.jspecify.annotations.NullMarked;
