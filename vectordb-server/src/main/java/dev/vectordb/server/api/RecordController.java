package dev.vectordb.server.api;

import dev.vectordb.server.dto.DeleteRecordsRequest;
import dev.vectordb.server.dto.DeleteRecordsResponse;
import dev.vectordb.server.dto.RecordDto;
import dev.vectordb.server.dto.ScrollRequest;
import dev.vectordb.server.dto.ScrollResponse;
import dev.vectordb.server.dto.UpsertRequest;
import dev.vectordb.server.dto.UpsertResponse;
import dev.vectordb.server.service.RecordService;
import jakarta.validation.Valid;
import java.io.IOException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Records of one collection (ADR-0009). */
@RestController
@RequestMapping("/v1/collections/{name}/records")
public class RecordController {

  private final RecordService records;

  public RecordController(RecordService records) {
    this.records = records;
  }

  @PutMapping
  public UpsertResponse upsert(@PathVariable String name, @Valid @RequestBody UpsertRequest request)
      throws IOException {
    return records.upsert(name, request.records());
  }

  @GetMapping("/{id}")
  public RecordDto get(@PathVariable String name, @PathVariable String id) throws IOException {
    return records.get(name, id);
  }

  @PostMapping("/scroll")
  public ScrollResponse scroll(@PathVariable String name, @Valid @RequestBody ScrollRequest request)
      throws IOException {
    return records.scroll(name, request);
  }

  @PostMapping("/delete")
  public DeleteRecordsResponse delete(
      @PathVariable String name, @Valid @RequestBody DeleteRecordsRequest request)
      throws IOException {
    return records.delete(name, request.ids());
  }
}
