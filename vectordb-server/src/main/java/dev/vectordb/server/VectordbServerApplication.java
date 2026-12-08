package dev.vectordb.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** Entry point of the vectordb HTTP service (ADR-0009). */
@SpringBootApplication
@ConfigurationPropertiesScan
public class VectordbServerApplication {

  public static void main(String[] args) {
    SpringApplication.run(VectordbServerApplication.class, args);
  }
}
