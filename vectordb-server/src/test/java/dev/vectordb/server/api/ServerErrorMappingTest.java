package dev.vectordb.server.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.vectordb.server.config.ProblemResponses;
import dev.vectordb.server.config.SecurityConfig;
import dev.vectordb.server.config.VectordbProperties;
import dev.vectordb.server.service.ErrorCode;
import dev.vectordb.server.service.SearchService;
import dev.vectordb.server.service.ServiceException;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** Server-side error codes, which a real collection cannot produce on demand. */
@WebMvcTest(
    controllers = SearchController.class,
    properties = "vectordb.data-dir=target/unused-data-dir")
@Import({SecurityConfig.class, ProblemResponses.class})
@EnableConfigurationProperties(VectordbProperties.class)
class ServerErrorMappingTest {

  private static final String BODY = "{\"mode\": \"keyword\", \"text\": \"x\"}";

  @Autowired MockMvc mvc;

  @MockitoBean SearchService search;

  private void expect(int status, String code) throws Exception {
    mvc.perform(
            post("/v1/collections/c/search").contentType(MediaType.APPLICATION_JSON).content(BODY))
        .andExpect(status().is(status))
        .andExpect(jsonPath("$.code").value(code));
  }

  @Test
  void anIoErrorIsAStorageError() throws Exception {
    when(search.search(anyString(), any())).thenThrow(new IOException("disk"));
    expect(500, "storage_error");
  }

  @Test
  void aClosedCollectionIsUnavailable() throws Exception {
    when(search.search(anyString(), any()))
        .thenThrow(new ServiceException(ErrorCode.COLLECTION_UNAVAILABLE, "closed"));
    expect(503, "collection_unavailable");
  }

  @Test
  void anUnexpectedErrorIsAnInternalError() throws Exception {
    when(search.search(anyString(), any())).thenThrow(new IllegalStateException("bug"));
    expect(500, "internal_error");
  }
}
