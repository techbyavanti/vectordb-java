package dev.vectordb.server.config;

import java.nio.file.Files;
import java.nio.file.Path;
import org.jspecify.annotations.Nullable;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Serves the built web UI from {@code vectordb.ui-dir} at {@code /ui/} (ADR-0011), as Qdrant serves
 * its dashboard from a static folder. Without the setting, nothing is served. The UI calls the API
 * from the same origin, so no CORS settings are needed.
 */
@Configuration
public class WebUiConfig implements WebMvcConfigurer {

  /** The URL path of the UI. */
  public static final String PATH = "/ui";

  private static final String INDEX = "index.html";

  private final @Nullable Path folder;

  /**
   * @throws IllegalStateException when {@code vectordb.ui-dir} is set but has no {@code index.html}
   */
  public WebUiConfig(VectordbProperties properties) {
    Path dir = properties.uiDir();
    if (dir != null && !Files.isRegularFile(dir.resolve(INDEX))) {
      throw new IllegalStateException(
          "vectordb.ui-dir has no "
              + INDEX
              + ": "
              + dir.toAbsolutePath()
              + " (build it with: cd vectordb-ui && npm ci && npm run build)");
    }
    this.folder = dir;
  }

  @Override
  public void addResourceHandlers(ResourceHandlerRegistry registry) {
    if (folder != null) {
      registry
          .addResourceHandler(PATH + "/**")
          .addResourceLocations(folder.toAbsolutePath().toUri().toString());
    }
  }

  @Override
  public void addViewControllers(ViewControllerRegistry registry) {
    if (folder != null) {
      registry.addRedirectViewController(PATH, PATH + "/");
      registry.addViewController(PATH + "/").setViewName("forward:" + PATH + "/" + INDEX);
    }
  }
}
