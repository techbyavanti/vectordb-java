package dev.vectordb.server.service;

import dev.vectordb.RecordPage;
import dev.vectordb.VectorRecord;
import dev.vectordb.server.dto.DeleteRecordsResponse;
import dev.vectordb.server.dto.RecordDto;
import dev.vectordb.server.dto.ScrollRequest;
import dev.vectordb.server.dto.ScrollResponse;
import dev.vectordb.server.dto.ScrolledRecordDto;
import dev.vectordb.server.dto.UpsertResponse;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/** Record writes and reads (ADR-0009). Thread-safe. */
@Service
public class RecordService {

  private final CollectionRegistry registry;
  private final FilterTranslator filters;
  private final Limits limits;

  public RecordService(CollectionRegistry registry, FilterTranslator filters, Limits limits) {
    this.registry = registry;
    this.filters = filters;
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

  /**
   * One page of records in ID order, with an optional filter. The page size is at most the batch
   * limit; without a size, the page has {@link ScrollRequest#DEFAULT_LIMIT} records, or the batch
   * limit when it is smaller.
   */
  public ScrollResponse scroll(String collection, ScrollRequest request) throws IOException {
    int limit = limits.pageSize(request.limit(), ScrollRequest.DEFAULT_LIMIT);
    Map<String, Object> f = request.filter();
    @Nullable Predicate<Map<String, Object>> filter = f == null ? null : filters.translate(f);
    RecordPage page = registry.call(collection, c -> c.scroll(request.after(), limit, filter));
    boolean vectors = request.includesVectors();
    List<ScrolledRecordDto> records =
        page.records().stream()
            .map(r ->
                new ScrolledRecordDto(r.id(), vectors ? r.vector() : null, r.metadata(), r.text()))
            .toList();
    return new ScrollResponse(records, page.next());
  }

  private static VectorRecord toRecord(RecordDto r) {
    Map<String, Object> metadata = r.metadata() == null ? Map.of() : r.metadata();
    return new VectorRecord(r.id(), r.vector(), metadata, r.text());
  }
}
