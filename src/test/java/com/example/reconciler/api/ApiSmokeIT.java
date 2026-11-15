package com.example.reconciler.api;

import static com.example.reconciler.JobTestSupport.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.example.reconciler.AbstractPostgresIT;
import com.example.reconciler.repo.MasterDataService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** Real HTTP against a real server on a random port: authentication, roles, import, run, and read models. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApiSmokeIT extends AbstractPostgresIT {

    @Value("${local.server.port}") int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired MasterDataService master;

    private final HttpClient http = HttpClient.newHttpClient();

    private HttpResponse<String> call(String method, String path, String key, String contentType, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        if (key != null) b.header("X-API-Key", key);
        if (contentType != null) b.header("Content-Type", contentType);
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void authenticationAndRolesAreEnforced() throws Exception {
        assertThat(call("GET", "/api/v1/clients", null, null, null).statusCode()).isEqualTo(401);
        assertThat(call("GET", "/api/v1/clients", "wrong", null, null).statusCode()).isEqualTo(401);
        assertThat(call("GET", "/api/v1/clients", "dev-auditor-key", null, null).statusCode()).isEqualTo(200);
        assertThat(call("POST", "/api/v1/runs", "dev-auditor-key", "application/json", "{}").statusCode()).isEqualTo(403);
        assertThat(call("POST", "/api/v1/runs", "dev-reviewer-key", "application/json", "{}").statusCode()).isEqualTo(403);
    }

    @Test
    void importRunAndReadBack() throws Exception {
        String csv = seedPaidInvoices(master, "API", 5);
        HttpResponse<String> imp = call("POST", "/api/v1/bank-imports?fileName=api.csv", "dev-operator-key", "text/csv", csv);
        assertThat(imp.statusCode()).isEqualTo(201);
        assertThat(call("POST", "/api/v1/bank-imports?fileName=api.csv", "dev-operator-key", "text/csv", csv).statusCode()).isEqualTo(200); // idempotent re-upload

        HttpResponse<String> start = call("POST", "/api/v1/runs", "dev-operator-key", "application/json", "{}");
        assertThat(start.statusCode()).isEqualTo(202);
        long runId = Long.parseLong(start.body().replaceAll(".*\"id\"\\s*:\\s*(\\d+).*", "$1"));
        assertThat(waitForRun(jdbc, runId)).isEqualTo("COMPLETED");

        HttpResponse<String> run = call("GET", "/api/v1/runs/" + runId, "dev-auditor-key", null, null);
        assertThat(run.statusCode()).isEqualTo(200);
        assertThat(run.body()).contains("COMPLETED");

        HttpResponse<String> decisions = call("GET", "/api/v1/decisions?runId=" + runId + "&outcome=AUTO_MATCH", "dev-auditor-key", null, null);
        assertThat(decisions.statusCode()).isEqualTo(200);
        assertThat(decisions.body()).contains("AUTO_MATCH");

        long decisionId = jdbc.queryForObject("SELECT min(id) FROM match_decision WHERE run_id = ?", Long.class, runId);
        HttpResponse<String> detail = call("GET", "/api/v1/decisions/" + decisionId, "dev-auditor-key", null, null);
        assertThat(detail.statusCode()).isEqualTo(200);
        assertThat(detail.body()).contains("evidence").contains("allocations");
    }
}
