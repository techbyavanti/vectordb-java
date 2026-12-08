package dev.vectordb.server.dto;

/**
 * A collection and its settings.
 *
 * @param records the number of live records
 */
public record CollectionResponse(
    String name, int dim, String metric, String storage, long records) {}
