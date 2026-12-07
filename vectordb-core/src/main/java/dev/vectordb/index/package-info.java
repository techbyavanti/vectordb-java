/**
 * Approximate nearest-neighbor index: HNSW graphs (ADR-0004).
 *
 * <p>This package uses only the JDK. It sees vectors only through {@link
 * dev.vectordb.index.NodeScorer} and {@link dev.vectordb.index.QueryScorer}, so it does not depend
 * on the storage layer. The types are public only so that other database packages can use them.
 *
 * <p>Code in this package is null-marked: types are non-null unless annotated {@code @Nullable}.
 */
@NullMarked
package dev.vectordb.index;

import org.jspecify.annotations.NullMarked;
