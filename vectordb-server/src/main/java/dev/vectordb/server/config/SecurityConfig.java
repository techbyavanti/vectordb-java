package dev.vectordb.server.config;

import dev.vectordb.server.service.ErrorCode;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;

/**
 * Security of the API (ADR-0009): a stateless API-key check on {@code /v1/**}; health, info, the
 * OpenAPI pages, and the web UI files (ADR-0011; they hold no data) are open. Without a configured
 * key, every request is allowed and a warning is logged.
 */
@Configuration
public class SecurityConfig {

  private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);

  private static final String[] OPEN_PATHS = {
    "/actuator/health/**",
    "/actuator/info",
    "/v3/api-docs/**",
    "/swagger-ui/**",
    "/swagger-ui.html",
    WebUiConfig.PATH,
    WebUiConfig.PATH + "/**"
  };

  @Bean
  SecurityFilterChain apiSecurity(
      HttpSecurity http, VectordbProperties properties, ProblemResponses problems)
      throws Exception {
    http.csrf(AbstractHttpConfigurer::disable) // no cookies or sessions: nothing to forge
        .httpBasic(AbstractHttpConfigurer::disable)
        .formLogin(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .exceptionHandling(e ->
            e.authenticationEntryPoint((request, response, failure) ->
                problems.write(
                    request,
                    response,
                    ErrorCode.UNAUTHORIZED,
                    "send a valid API key in the " + ApiKeyFilter.HEADER + " header")));
    VectordbProperties.Security security = properties.security();
    if (security.enabled()) {
      http.addFilterBefore(
              new ApiKeyFilter(Objects.requireNonNull(security.apiKey())),
              AuthorizationFilter.class)
          .authorizeHttpRequests(
              a -> a.requestMatchers(OPEN_PATHS).permitAll().anyRequest().authenticated());
    } else {
      log.warn("vectordb.security.api-key is not set: the API accepts requests without a key");
      http.authorizeHttpRequests(a -> a.anyRequest().permitAll());
    }
    return http.build();
  }

  /**
   * No users: clients authenticate with the API key only. This bean also stops Spring Boot from
   * creating a default user with a generated password.
   */
  @Bean
  UserDetailsService noUsers() {
    return new InMemoryUserDetailsManager();
  }
}
