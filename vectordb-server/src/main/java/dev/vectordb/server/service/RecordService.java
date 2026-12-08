package dev.vectordb.server.service;

import dev.vectordb.VectorRecord;
import dev.vectordb.server.dto.DeleteRecordsResponse;
import dev.vectordb.server.dto.RecordDto;
import dev.vectordb.server.dto.UpsertResponse;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/** Record writes and reads (ADR-0009). Thread-safe. */
@Service
public class RecordService {

  private final CollectionRegistry registry;
  private final Limits limits;

  public RecordService(CollectionRegistry registry, Limits limits) {
    this.registry = registry;
    this.limits = limits;
  }

  /** Writes all records in one batch: all of them or none. */
  public UpsertResponse upsert(String collection, List<RecordDto> records) throws IOException {
    limits.checkBatch(records.size(), "records");
    List<VectorRecord> batch = records.stream().map(RecordService::toRecord).toList();
    registry.run(collection, c -> c.upsert(batch));
    return new UpsertResponse(batch.size());
  }

  /**
   * The record {@code id}.
   *
   * @throws ServiceException {@link ErrorCode#RECORD_NOT_FOUND} when it does not exist
   */
  public RecordDto get(String collection, String id) throws IOException {
    VectorRecord r =
        registry
            .call(collection, c -> c.get(id))
            .orElseThrow(() ->
                new ServiceException(
                    ErrorCode.RECORD_NOT_FOUND,
                    "record '" + id + "' does not exist in '" + collection + "'"));
    return new RecordDto(r.id(), r.vector(), r.metadata(), r.text());
  }

  /** Deletes the records that exist; IDs that do not exist are not an error. */
  public DeleteRecordsResponse delete(String collection, List<String> ids) throws IOException {
    limits.checkBatch(ids.size(), "ids");
    return new DeleteRecordsResponse(registry.call(collection, c -> c.delete(ids)));
  }

  private static VectorRecord toRecord(RecordDto r) {
    Map<String, Object> metadata = r.metadata() == null ? Map.of() : r.metadata();
    return new VectorRecord(r.id(), r.vector(), metadata, r.text());
  }
}
