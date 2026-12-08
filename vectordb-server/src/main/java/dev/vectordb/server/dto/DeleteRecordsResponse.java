package dev.vectordb.server.dto;

/** Result of a delete: the number of records that existed and were deleted. */
public record DeleteRecordsResponse(int deleted) {}
