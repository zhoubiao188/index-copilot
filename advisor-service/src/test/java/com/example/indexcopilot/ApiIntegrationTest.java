package com.example.indexcopilot;

import com.example.indexcopilot.api.DemoData;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "lab.seed-rows=120000",
        "lab.benchmark-warmup=4",
        "lab.benchmark-runs=12"
})
class ApiIntegrationTest {

    @Autowired
    private TestRestTemplate rest;

    @Test
    void runsAnalysisAndApprovesThroughHttpApi() throws InterruptedException {
        JsonNode created = postAnalysis(DemoData.DEMO_SQL);
        String id = created.path("id").asText();
        assertThat(id).isNotBlank();

        JsonNode view = awaitTerminal(id);
        assertThat(view.path("status").asText()).isEqualTo("AWAITING_APPROVAL");
        assertThat(view.path("winnerIndex").asText()).isNotBlank();
        assertThat(view.path("productionDdl").asText()).contains("CREATE INDEX");

        JsonNode approved = postJson("/api/analyses/" + id + "/approve",
                Map.of("approver", "dba-oncall", "note", "reviewed in shadow lab"));
        assertThat(approved.path("status").asText()).isEqualTo("APPROVED");
        assertThat(approved.path("approval").path("status").asText()).isEqualTo("APPROVED");
    }

    @Test
    void dangerousSqlIsReportedAsBlocked() throws InterruptedException {
        JsonNode created = postAnalysis("DELETE FROM orders WHERE id = 1");
        JsonNode view = awaitTerminal(created.path("id").asText());

        assertThat(view.path("status").asText()).isEqualTo("BLOCKED");
        assertThat(view.path("steps").toString()).contains("sql.guard");
        assertThat(view.path("productionDdl").isNull()).isTrue();
    }

    @Test
    void rejectsBlankSqlAtHttpBoundary() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<JsonNode> response = rest.postForEntity(
                "/api/analyses", new HttpEntity<>(Map.of("sql", "   "), headers), JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void exposesDemoAndSchema() {
        JsonNode demo = rest.getForObject("/api/demo", JsonNode.class);
        assertThat(demo.path("sql").asText()).contains("tenant_id");
        assertThat(demo.path("seededRows").asInt()).isEqualTo(120000);

        JsonNode schema = rest.getForObject("/api/schema", JsonNode.class);
        assertThat(schema.path("table").asText()).isEqualTo("orders");
        assertThat(schema.path("indexes").isArray()).isTrue();
    }

    private JsonNode postAnalysis(String sql) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<JsonNode> response = rest.postForEntity(
                "/api/analyses", new HttpEntity<>(Map.of("sql", sql), headers), JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(response.getBody()).isNotNull();
        return response.getBody();
    }

    private JsonNode postJson(String path, Map<String, String> body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<JsonNode> response = rest.postForEntity(
                path, new HttpEntity<>(body, headers), JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        return response.getBody();
    }

    private JsonNode awaitTerminal(String id) throws InterruptedException {
        for (int i = 0; i < 160; i++) {
            JsonNode view = rest.getForObject("/api/analyses/" + id, JsonNode.class);
            String status = view.path("status").asText();
            if (!"QUEUED".equals(status) && !"RUNNING".equals(status)) {
                return view;
            }
            Thread.sleep(250);
        }
        throw new AssertionError("analysis did not finish: " + id);
    }
}
