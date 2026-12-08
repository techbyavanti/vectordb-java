package dev.vectordb.server.dto;

/** Result of an upsert: the number of records written. */
public record UpsertResponse(int upserted) {}
