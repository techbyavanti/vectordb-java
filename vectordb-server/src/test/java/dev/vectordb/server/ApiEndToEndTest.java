package dev.vectordb.server;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * End-to-end tests of the HTTP API (ADR-0009) on a real data directory: every endpoint and every
 * client error code. Authentication is off here; {@link SecurityTest} covers it.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ApiEndToEndTest {

  @TempDir static Path dataDir;

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("vectordb.data-dir", () -> dataDir.toString());
    registry.add("vectordb.limits.max-batch", () -> "3");
    registry.add("vectordb.limits.max-k", () -> "50");
    registry.add("vectordb.limits.max-request-bytes", () -> "4096");
  }

  @Autowired MockMvc mvc;

  private ResultActions send(
      org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
      String json)
      throws Exception {
    return mvc.perform(request.contentType(MediaType.APPLICATION_JSON).content(json));
  }

  private void createWithRecords(String name) throws Exception {
    send(put("/v1/collections/" + name), "{\"dim\": 2, \"metric\": \"cosine\"}")
        .andExpect(status().isCreated());
    send(
            put("/v1/collections/" + name + "/records"),
            """
            {"records": [
              {"id": "a", "vector": [1, 0], "metadata": {"year": 2020, "tag": "x"}, "text": "red apple"},
              {"id": "b", "vector": [0, 1], "metadata": {"year": 2024, "tag": "y"}, "text": "green pear"},
              {"id": "c", "vector": [1, 1], "metadata": {"year": 2022, "tag": "x"}, "text": "red pear"}
            ]}
            """)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.upserted").value(3));
  }

  private static ResultActions problem(ResultActions r, int status, String code) throws Exception {
    return r.andExpect(status().is(status))
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(status))
        .andExpect(jsonPath("$.code").value(code));
  }

  @Test
  void collectionLifecycle() throws Exception {
    send(put("/v1/collections/life"), "{\"dim\": 3, \"metric\": \"L2\", \"storage\": \"int8\"}")
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.name").value("life"))
        .andExpect(jsonPath("$.metric").value("l2"))
        .andExpect(jsonPath("$.storage").value("int8"))
        .andExpect(jsonPath("$.records").value(0));
    mvc.perform(get("/v1/collections"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.collections[*].name", hasItem("life")));
    mvc.perform(get("/v1/collections/life")).andExpect(jsonPath("$.dim").value(3));
    problem(
        send(put("/v1/collections/life"), "{\"dim\": 3, \"metric\": \"l2\"}"),
        409,
        "collection_exists");
    mvc.perform(delete("/v1/collections/life")).andExpect(status().isNoContent());
    problem(mvc.perform(get("/v1/collections/life")), 404, "collection_not_found");
    problem(mvc.perform(delete("/v1/collections/life")), 404, "collection_not_found");
  }

  @Test
  void recordsAreWrittenReadAndDeleted() throws Exception {
    createWithRecords("rec");
    mvc.perform(get("/v1/collections/rec/records/a"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value("a"))
        .andExpect(jsonPath("$.metadata.tag").value("x"))
        .andExpect(jsonPath("$.text").value("red apple"));
    problem(mvc.perform(get("/v1/collections/rec/records/zz")), 404, "record_not_found");
    send(post("/v1/collections/rec/records/delete"), "{\"ids\": [\"a\", \"zz\"]}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.deleted").value(1));
    mvc.perform(get("/v1/collections/rec")).andExpect(jsonPath("$.records").value(2));
    mvc.perform(post("/v1/collections/rec/flush")).andExpect(status().isNoContent());
    mvc.perform(post("/v1/collections/rec/compact"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.compactions").value(0));
  }

  @Test
  void indexedFieldsAreCreatedAndUsedByFilters() throws Exception {
    send(
            put("/v1/collections/indexed"),
            "{\"dim\": 2, \"metric\": \"l2\", \"indexedFields\": [\"tag\", \"year\"]}")
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.indexedFields", contains("tag", "year")));
    send(
            put("/v1/collections/indexed/records"),
            """
            {"records": [
              {"id": "a", "vector": [1, 0], "metadata": {"year": 2020, "tag": "x"}},
              {"id": "b", "vector": [0, 1], "metadata": {"year": 2024, "tag": "y"}}
            ]}
            """)
        .andExpect(status().isOk());
    mvc.perform(post("/v1/collections/indexed/flush")).andExpect(status().isNoContent());
    send(
            post("/v1/collections/indexed/search"),
            "{\"mode\": \"vector\", \"vector\": [1, 0], \"filter\": {\"year\": {\"$gte\": 2021}}}")
        .andExpect(jsonPath("$.hits[*].id", contains("b")));
    problem(
        send(
            put("/v1/collections/badindex"),
            "{\"dim\": 2, \"metric\": \"l2\", \"indexedFields\": [\"\"]}"),
        400,
        "validation_failed");
  }

  @Test
  void scrollPagesThroughRecordsInIdOrder() throws Exception {
    createWithRecords("page");
    send(post("/v1/collections/page/records/scroll"), "{\"limit\": 2}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.records[*].id", contains("a", "b")))
        .andExpect(jsonPath("$.records[0].vector").doesNotExist())
        .andExpect(jsonPath("$.records[0].text").value("red apple"))
        .andExpect(jsonPath("$.next").value("b"));
    send(
            post("/v1/collections/page/records/scroll"),
            "{\"after\": \"b\", \"limit\": 2, \"withVectors\": true}")
        .andExpect(jsonPath("$.records[*].id", contains("c")))
        .andExpect(jsonPath("$.records[0].vector", hasSize(2)))
        .andExpect(jsonPath("$.next").doesNotExist());
    send(post("/v1/collections/page/records/scroll"), "{\"filter\": {\"tag\": \"x\"}}")
        .andExpect(jsonPath("$.records[*].id", contains("a", "c")))
        .andExpect(jsonPath("$.next").doesNotExist());
    problem(
        send(post("/v1/collections/page/records/scroll"), "{\"limit\": 4}"), 400, "limit_exceeded");
    problem(
        send(post("/v1/collections/page/records/scroll"), "{\"limit\": 0}"),
        400,
        "validation_failed");
    problem(send(post("/v1/collections/nope/records/scroll"), "{}"), 404, "collection_not_found");
  }

  @Test
  void searchInEachModeWithAFilter() throws Exception {
    createWithRecords("find");
    send(
            post("/v1/collections/find/search"),
            "{\"mode\": \"vector\", \"vector\": [1, 0], \"k\": 2}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.hits[*].id", contains("a", "c")));
    send(
            post("/v1/collections/find/search"),
            "{\"mode\": \"keyword\", \"text\": \"pear\", \"filter\": {\"tag\": {\"$eq\": \"x\"}}}")
        .andExpect(jsonPath("$.hits[*].id", contains("c")));
    send(
            post("/v1/collections/find/search"),
            """
            {"mode": "hybrid", "vector": [0, 1], "text": "red", "k": 3,
             "filter": {"$or": [{"year": {"$gte": 2023}}, {"tag": "x"}]},
             "fusion": {"rrfK": 60, "keywordWeight": 1.0}}
            """)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.hits", hasSize(3)));
    send(
            post("/v1/collections/find/search"),
            "{\"mode\": \"vector\", \"vector\": [1, 0], \"filter\": {\"year\": {\"$lt\": 2021}}}")
        .andExpect(jsonPath("$.hits[*].id", contains("a")));
  }

  @Test
  void clientErrorsHaveTheirCodes() throws Exception {
    createWithRecords("err");
    problem(
            send(put("/v1/collections/err2"), "{\"dim\": 0, \"metric\": \"hamming\"}"),
            400,
            "validation_failed")
        .andExpect(jsonPath("$.errors[*].field", hasItem("dim")))
        .andExpect(jsonPath("$.errors[*].field", hasItem("metric")));
    problem(
        send(put("/v1/collections/Bad.Name"), "{\"dim\": 2, \"metric\": \"dot\"}"),
        400,
        "validation_failed");
    problem(
        send(
            put("/v1/collections/err/records"),
            "{\"records\": [{\"id\": \"x\", \"vector\": [1, 2, 3]}]}"),
        400,
        "invalid_request");
    problem(
        send(put("/v1/collections/err/records"), "{\"records\": [{\"id\": "),
        400,
        "malformed_request");
    problem(
        send(post("/v1/collections/err/search"), "{\"mode\": \"vector\", \"text\": \"no vector\"}"),
        400,
        "invalid_request");
    problem(
        send(
            post("/v1/collections/err/search"),
            "{\"mode\": \"keyword\", \"text\": \"x\", \"filter\": {\"tag\": {\"$regex\": \"x\"}}}"),
        400,
        "invalid_filter");
    problem(
        send(
            post("/v1/collections/err/search"),
            "{\"mode\": \"keyword\", \"text\": \"x\", \"k\": 51}"),
        400,
        "limit_exceeded");
    problem(
        send(post("/v1/collections/err/records/delete"), "{\"ids\": [\"1\", \"2\", \"3\", \"4\"]}"),
        400,
        "limit_exceeded");
    problem(
        send(
            post("/v1/collections/err/search"),
            "{\"mode\": \"keyword\", \"text\": \"" + "x".repeat(5000) + "\"}"),
        413,
        "payload_too_large");
    problem(mvc.perform(get("/v1/nothing-here")), 404, "not_found");
    problem(mvc.perform(delete("/v1/collections/err/records")), 405, "method_not_allowed");
    problem(
        mvc.perform(
            post("/v1/collections/err/search").contentType(MediaType.TEXT_PLAIN).content("x")),
        415,
        "unsupported_media_type");
  }

  @Test
  void healthAndOpenApiAreServed() throws Exception {
    mvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk());
    mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk());
    mvc.perform(get("/v3/api-docs"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.paths['/v1/collections/{name}/search']").exists());
  }
}
