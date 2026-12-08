package dev.vectordb.server.api;

import dev.vectordb.server.config.RequestSizeFilter;
import dev.vectordb.server.service.ErrorCode;
import dev.vectordb.server.service.ServiceException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.method.ParameterErrors;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * Maps every error to RFC 9457 Problem Details with the extension field {@code code}, and {@code
 * errors} (a list of {@code field} and {@code message}) for validation errors (ADR-0009).
 */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

  /** A field that failed validation. */
  public record FieldError(String field, String message) {}

  @ExceptionHandler(ServiceException.class)
  ProblemDetail service(ServiceException e) {
    return problem(e.errorCode(), e.detail());
  }

  @ExceptionHandler(IOException.class)
  ProblemDetail storage(IOException e) {
    log.error("storage error", e);
    return problem(ErrorCode.STORAGE_ERROR, "the collection could not read or write its files");
  }

  /** The top-level boundary for errors that no other handler maps: a bug, not a client error. */
  @ExceptionHandler(RuntimeException.class)
  ProblemDetail unexpected(RuntimeException e) {
    log.error("unexpected error", e);
    return problem(ErrorCode.INTERNAL_ERROR, "the server could not complete the request");
  }

  @Override
  protected @Nullable ResponseEntity<Object> handleMethodArgumentNotValid(
      MethodArgumentNotValidException e,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    List<FieldError> errors =
        e.getBindingResult().getFieldErrors().stream()
            .map(f -> new FieldError(f.getField(), String.valueOf(f.getDefaultMessage())))
            .toList();
    return validationFailed(errors);
  }

  @Override
  protected @Nullable ResponseEntity<Object> handleHandlerMethodValidationException(
      HandlerMethodValidationException e,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    List<FieldError> errors = new ArrayList<>();
    for (ParameterValidationResult r : e.getParameterValidationResults()) {
      if (r instanceof ParameterErrors body) {
        // A @Valid body: report its fields.
        body.getFieldErrors()
            .forEach(f ->
                errors.add(new FieldError(f.getField(), String.valueOf(f.getDefaultMessage()))));
      } else {
        String name = r.getMethodParameter().getParameterName();
        r.getResolvableErrors()
            .forEach(m ->
                errors.add(
                    new FieldError(
                        name == null ? "parameter" : name, String.valueOf(m.getDefaultMessage()))));
      }
    }
    return validationFailed(errors);
  }

  @Override
  protected @Nullable ResponseEntity<Object> handleHttpMessageNotReadable(
      HttpMessageNotReadableException e,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    if (hasCause(e, RequestSizeFilter.PayloadTooLargeException.class)) {
      return response(ErrorCode.PAYLOAD_TOO_LARGE, "the request body is too large");
    }
    return response(ErrorCode.MALFORMED_REQUEST, "the request body is not valid JSON for this API");
  }

  @Override
  protected @Nullable ResponseEntity<Object> handleExceptionInternal(
      Exception e,
      @Nullable Object body,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    ResponseEntity<Object> response =
        super.handleExceptionInternal(e, body, headers, status, request);
    if (response != null
        && response.getBody() instanceof ProblemDetail p
        && p.getProperties() == null) {
      p.setProperty("code", codeFor(e, status).code());
    }
    return response;
  }

  private static ErrorCode codeFor(Exception e, HttpStatusCode status) {
    if (e instanceof NoResourceFoundException) {
      return ErrorCode.NOT_FOUND;
    }
    if (e instanceof HttpRequestMethodNotSupportedException) {
      return ErrorCode.METHOD_NOT_ALLOWED;
    }
    if (e instanceof HttpMediaTypeNotSupportedException) {
      return ErrorCode.UNSUPPORTED_MEDIA_TYPE;
    }
    return status.is4xxClientError() ? ErrorCode.INVALID_REQUEST : ErrorCode.INTERNAL_ERROR;
  }

  private static ResponseEntity<Object> validationFailed(List<FieldError> errors) {
    ProblemDetail p = problem(ErrorCode.VALIDATION_FAILED, "the request has invalid fields");
    p.setProperty("errors", errors);
    return ResponseEntity.status(p.getStatus()).body(p);
  }

  private static ResponseEntity<Object> response(ErrorCode code, String detail) {
    ProblemDetail p = problem(code, detail);
    return ResponseEntity.status(p.getStatus()).body(p);
  }

  static ProblemDetail problem(ErrorCode code, String detail) {
    ProblemDetail p =
        ProblemDetail.forStatusAndDetail(HttpStatus.valueOf(code.httpStatus()), detail);
    p.setProperty("code", code.code());
    return p;
  }

  private static boolean hasCause(Throwable e, Class<? extends Throwable> type) {
    for (Throwable t = e; t != null; t = t.getCause()) {
      if (type.isInstance(t)) {
        return true;
      }
    }
    return false;
  }
}
