package dev.vectordb.server.dto;

/**
 * The rule for collection names (ADR-0009). A name is also a directory name, so the pattern also
 * prevents path traversal.
 */
public final class CollectionNames {

  /**
   * Lowercase letters, digits, {@code _}, and {@code -}; 1 to 64 characters; not a leading sign.
   */
  public static final String PATTERN = "[a-z0-9][a-z0-9_-]{0,63}";

  private CollectionNames() {}

  /** True when {@code name} is a valid collection name. */
  public static boolean isValid(String name) {
    return name.matches(PATTERN);
  }
}
