package dev.vectordb.server.config;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

import dev.vectordb.Durability;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** A body without a length is counted while it is read. */
class RequestSizeFilterTest {

  @Test
  void readingPastTheLimitFails() {
    VectordbProperties props =
        new VectordbProperties(
            Path.of("unused"),
            Durability.REQUEST,
            new VectordbProperties.Security(null),
            new VectordbProperties.Limits(10, 1000, 1000),
            null);
    RequestSizeFilter filter = new RequestSizeFilter(props, mock(ProblemResponses.class));
    MockHttpServletRequest chunked =
        new MockHttpServletRequest("POST", "/v1/collections/c/search") {
          @Override
          public long getContentLengthLong() {
            return -1; // as with Transfer-Encoding: chunked
          }
        };
    chunked.setContent(new byte[64]);
    assertThrows(
        RequestSizeFilter.PayloadTooLargeException.class,
        () ->
            filter.doFilter(
                chunked,
                new MockHttpServletResponse(),
                (request, response) -> request.getInputStream().readAllBytes()));
  }
}
