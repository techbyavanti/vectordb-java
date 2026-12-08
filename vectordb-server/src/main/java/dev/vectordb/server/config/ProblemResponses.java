package dev.vectordb.server.config;

import dev.vectordb.server.service.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes an RFC 9457 Problem Details response from a servlet filter, where the MVC error handler
 * does not run (authentication, request size). The fields are the same as those of {@code
 * ApiExceptionHandler}: {@code title}, {@code status}, {@code detail}, and {@code code}; {@code
 * type} is the default {@code about:blank}. Thread-safe.
 */
@Component
public class ProblemResponses {

  private final JsonMapper json;

  public ProblemResponses(JsonMapper json) {
    this.json = json;
  }

  /** Writes the problem and commits the response. */
  public void write(
      HttpServletRequest request, HttpServletResponse response, ErrorCode code, String detail)
      throws IOException {
    HttpStatus status = HttpStatus.valueOf(code.httpStatus());
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("title", status.getReasonPhrase());
    body.put("status", status.value());
    body.put("detail", detail);
    body.put("code", code.code());
    response.setStatus(status.value());
    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    json.writeValue(response.getOutputStream(), body);
  }
}
