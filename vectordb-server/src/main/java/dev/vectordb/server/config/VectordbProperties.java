package dev.vectordb.server.config;

import dev.vectordb.Durability;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.nio.file.Path;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Settings of the service, under the prefix {@code vectordb} (ADR-0009). Immutable and thread-safe.
 *
 * @param dataDir the directory that holds one directory per collection
 * @param durability when a write is forced to disk, for every collection (ADR-0001)
 * @param uiDir the folder of the built web UI, served at {@code /ui/} (ADR-0011); absent: no UI
 */
@Validated
@ConfigurationProperties("vectordb")
public record VectordbProperties(
    @NotNull Path dataDir,
    @DefaultValue("REQUEST") Durability durability,
    @Valid @DefaultValue Security security,
    @Valid @DefaultValue Limits limits,
    @Nullable Path uiDir) {

  /**
   * Authentication settings.
   *
   * @param apiKey the key that clients send in the {@code X-API-Key} header; empty or absent turns
   *     authentication off (local use only)
   */
  public record Security(@Nullable String apiKey) {

    /** True when requests must carry the API key. */
    public boolean enabled() {
      return apiKey != null && !apiKey.isBlank();
    }
  }

  /**
   * Request limits.
   *
   * @param maxRequestBytes the largest request body
   * @param maxBatch the most records per upsert and IDs per delete
   * @param maxK the largest {@code k} of a search
   */
  public record Limits(
      @DefaultValue("33554432") @Positive long maxRequestBytes,
      @DefaultValue("1000") @Positive int maxBatch,
      @DefaultValue("1000") @Positive int maxK) {}
}
