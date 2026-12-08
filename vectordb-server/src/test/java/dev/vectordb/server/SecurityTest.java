package dev.vectordb.server;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** API-key authentication (ADR-0009). */
@SpringBootTest
@AutoConfigureMockMvc
class SecurityTest {

  @TempDir static Path dataDir;

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("vectordb.data-dir", () -> dataDir.toString());
    registry.add("vectordb.security.api-key", () -> "s3cret-key");
  }

  @Autowired MockMvc mvc;

  @Test
  void aRequestWithoutTheKeyIsUnauthorized() throws Exception {
    mvc.perform(get("/v1/collections"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("unauthorized"));
  }

  @Test
  void aWrongKeyIsUnauthorized() throws Exception {
    mvc.perform(get("/v1/collections").header("X-API-Key", "s3cret-kez"))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void theRightKeyIsAccepted() throws Exception {
    mvc.perform(get("/v1/collections").header("X-API-Key", "s3cret-key"))
        .andExpect(status().isOk());
  }

  @Test
  void healthAndOpenApiNeedNoKey() throws Exception {
    mvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk());
    mvc.perform(get("/v3/api-docs")).andExpect(status().isOk());
  }
}
