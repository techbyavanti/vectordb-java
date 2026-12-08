package dev.vectordb.server;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** The web UI files and the service settings (ADR-0011), with an API key configured. */
@SpringBootTest
@AutoConfigureMockMvc
class WebUiTest {

  @TempDir static Path dataDir;
  @TempDir static Path uiDir;

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    try {
      Files.writeString(uiDir.resolve("index.html"), "<!doctype html><title>vectordb</title>");
      Files.createDirectories(uiDir.resolve("assets"));
      Files.writeString(uiDir.resolve("assets/app.js"), "console.log('ui')");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    registry.add("vectordb.data-dir", () -> dataDir.toString());
    registry.add("vectordb.ui-dir", () -> uiDir.toString());
    registry.add("vectordb.security.api-key", () -> "s3cret-key");
  }

  @Autowired MockMvc mvc;

  @Test
  void theUiFilesNeedNoKey() throws Exception {
    mvc.perform(get("/ui/assets/app.js"))
        .andExpect(status().isOk())
        .andExpect(content().string("console.log('ui')"));
  }

  @Test
  void theUiRootServesTheIndexPage() throws Exception {
    mvc.perform(get("/ui")).andExpect(redirectedUrl("/ui/"));
    mvc.perform(get("/ui/")).andExpect(forwardedUrl("/ui/index.html"));
  }

  @Test
  void theApiStillNeedsTheKey() throws Exception {
    mvc.perform(get("/v1/collections")).andExpect(status().isUnauthorized());
  }

  @Test
  void infoShowsTheLimitsButNotTheKey() throws Exception {
    mvc.perform(get("/actuator/info"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.vectordb.limits.maxBatch").value(1000))
        .andExpect(jsonPath("$.vectordb.limits.maxK").value(1000))
        .andExpect(jsonPath("$.vectordb.authentication").value(true))
        .andExpect(jsonPath("$.vectordb.ui").value(true))
        .andExpect(content().string(not(containsString("s3cret-key"))));
  }
}
