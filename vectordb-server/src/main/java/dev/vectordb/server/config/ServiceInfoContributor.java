package dev.vectordb.server.config;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.actuate.info.Info;
import org.springframework.boot.actuate.info.InfoContributor;
import org.springframework.stereotype.Component;

/**
 * Adds the service settings to {@code /actuator/info} (ADR-0011): durability, request limits, and
 * whether the web UI is served. These values are not secret; the API key is never shown. The web UI
 * reads the limits to size its upload batches. Thread-safe: it reads immutable properties.
 */
@Component
public class ServiceInfoContributor implements InfoContributor {

  private final VectordbProperties properties;

  public ServiceInfoContributor(VectordbProperties properties) {
    this.properties = properties;
  }

  @Override
  public void contribute(Info.Builder builder) {
    VectordbProperties.Limits limits = properties.limits();
    Map<String, Object> limitDetails = new LinkedHashMap<>();
    limitDetails.put("maxRequestBytes", limits.maxRequestBytes());
    limitDetails.put("maxBatch", limits.maxBatch());
    limitDetails.put("maxK", limits.maxK());
    Map<String, Object> details = new LinkedHashMap<>();
    details.put("durability", properties.durability().name());
    details.put("authentication", properties.security().enabled());
    details.put("ui", properties.uiDir() != null);
    details.put("limits", limitDetails);
    builder.withDetail("vectordb", details);
  }
}
