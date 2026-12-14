package dev.vectordb.server.service;

import dev.vectordb.server.config.VectordbProperties;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** Checks the configurable request limits (ADR-0009). Thread-safe. */
@Component
public class Limits {

  private final VectordbProperties.Limits limits;

  public Limits(VectordbProperties properties) {
    this.limits = properties.limits();
  }

  /** Rejects a batch of more than {@code maxBatch} items. */
  public void checkBatch(int size, String what) {
    if (size > limits.maxBatch()) {
      throw new ServiceException(
          ErrorCode.LIMIT_EXCEEDED,
          what + ": " + size + " items; at most " + limits.maxBatch() + " are allowed");
    }
  }

  /**
   * The page size of a scroll: {@code requested}, which must not be above {@code maxBatch}, or the
   * smaller of {@code fallback} and {@code maxBatch} when the request has no size.
   */
  public int pageSize(@Nullable Integer requested, int fallback) {
    if (requested == null) {
      return Math.min(fallback, limits.maxBatch());
    }
    checkBatch(requested, "limit");
    return requested;
  }

  /** Rejects a {@code k} above {@code maxK}. */
  public void checkK(int k) {
    if (k > limits.maxK()) {
      throw new ServiceException(
          ErrorCode.LIMIT_EXCEEDED, "k is " + k + "; at most " + limits.maxK() + " is allowed");
    }
  }
}
