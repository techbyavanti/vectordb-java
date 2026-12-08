package dev.vectordb.server.dto;

/** Result of a compaction: the number of merges that ran. */
public record CompactResponse(int compactions) {}
