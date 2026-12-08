package dev.vectordb.server.service;

/** A request that the service cannot carry out, with the error code for the response. */
public class ServiceException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final ErrorCode errorCode;
  private final String detail;

  public ServiceException(ErrorCode errorCode, String detail) {
    super(detail);
    this.errorCode = errorCode;
    this.detail = detail;
  }

  public ServiceException(ErrorCode errorCode, String detail, Throwable cause) {
    super(detail, cause);
    this.errorCode = errorCode;
    this.detail = detail;
  }

  public ErrorCode errorCode() {
    return errorCode;
  }

  /** The message for the client; never null. */
  public String detail() {
    return detail;
  }
}
