package dev.vectordb.server.service;

import dev.vectordb.server.config.VectordbProperties;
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

  /** Rejects a {@code k} above {@code maxK}. */
  public void checkK(int k) {
    if (k > limits.maxK()) {
      throw new ServiceException(
          ErrorCode.LIMIT_EXCEEDED, "k is " + k + "; at most " + limits.maxK() + " is allowed");
    }
  }
}
