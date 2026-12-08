package dev.vectordb.server.service;

import java.util.Locale;

/**
 * The stable, machine-readable error codes of the API (ADR-0009), with their HTTP status. A new
 * error is a new constant; the error handler does not change.
 */
public enum ErrorCode {
  COLLECTION_NOT_FOUND(404),
  COLLECTION_EXISTS(409),
  RECORD_NOT_FOUND(404),
  INVALID_REQUEST(400),
  INVALID_FILTER(400),
  LIMIT_EXCEEDED(400),
  VALIDATION_FAILED(400),
  MALFORMED_REQUEST(400),
  UNAUTHORIZED(401),
  NOT_FOUND(404),
  METHOD_NOT_ALLOWED(405),
  UNSUPPORTED_MEDIA_TYPE(415),
  PAYLOAD_TOO_LARGE(413),
  COLLECTION_UNAVAILABLE(503),
  STORAGE_ERROR(500),
  INTERNAL_ERROR(500);

  private final int httpStatus;

  ErrorCode(int httpStatus) {
    this.httpStatus = httpStatus;
  }

  /** The HTTP status of a response with this code. */
  public int httpStatus() {
    return httpStatus;
  }

  /** The code as it appears in a response, for example {@code collection_not_found}. */
  public String code() {
    return name().toLowerCase(Locale.ROOT);
  }
}
