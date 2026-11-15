package com.example.reconciler.api;

import com.example.reconciler.batch.RunService;
import com.example.reconciler.engine.RuleConfig;
import com.example.reconciler.imports.BankImportService;
import com.example.reconciler.repo.MasterDataService;
import com.example.reconciler.repo.RuleConfigRepository;
import com.example.reconciler.review.ReviewService;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * REST API (v1). Thin by design: parsing, delegation, status codes. All rules live in services; all reads in QueryRepository.
 * Errors are mapped centrally in ApiExceptionHandler. Role checks are done by ApiKeyFilter.
 */
@RestController
@RequestMapping("/api/v1")
public class ApiController {

    public record ClientRequest(String code, String legalName, List<String> aliases, List<String> bankAccounts) {}
    public record InvoiceRequest(String clientCode, String invoiceNo, LocalDate issueDate, LocalDate dueDate, String amount, String currency) {}
    public record RunRequest(Long ruleConfigId) {}
    public record RuleConfigRequest(Integer autoThreshold, Integer margin, Integer candidateCap, Boolean multiInvoiceEnabled, Boolean fxEnabled, String description) {}

    private final MasterDataService master;
    private final BankImportService imports;
    private final RunService runs;
    private final ReviewService review;
    private final RuleConfigRepository ruleConfigs;
    private final QueryRepository queries;

    public ApiController(MasterDataService master, BankImportService imports, RunService runs, ReviewService review,
                         RuleConfigRepository ruleConfigs, QueryRepository queries) {
        this.master = master;
        this.imports = imports;
        this.runs = runs;
        this.review = review;
        this.ruleConfigs = ruleConfigs;
        this.queries = queries;
    }

    private static String actor(HttpServletRequest r) {
        Object a = r.getAttribute(ApiKeyFilter.ACTOR_ATTRIBUTE);
        return a == null ? "anonymous" : a.toString();
    }

    // ---- session / overview
    @GetMapping("/me")
    Map<String, String> me(HttpServletRequest r) {
        return Map.of("role", actor(r));
    }

    @GetMapping("/summary")
    Map<String, Object> summary() {
        return queries.summary();
    }

    @GetMapping("/runs")
    List<Map<String, Object>> runList(@RequestParam(required = false) Integer limit) {
        return queries.runs(limit);
    }

    // ---- master data
    @PostMapping("/clients")
    ResponseEntity<Map<String, Object>> createClient(@RequestBody ClientRequest b, HttpServletRequest r) {
        long id = master.createClient(b.code(), b.legalName(), b.aliases() == null ? List.of() : b.aliases(),
                b.bankAccounts() == null ? List.of() : b.bankAccounts(), actor(r));
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("id", id));
    }

    @GetMapping("/clients")
    List<Map<String, Object>> clients(@RequestParam(required = false) Integer limit) {
        return queries.clients(limit);
    }

    @PostMapping("/invoices")
    ResponseEntity<Map<String, Object>> createInvoice(@RequestBody InvoiceRequest b, HttpServletRequest r) {
        long id = master.createInvoice(b.clientCode(), b.invoiceNo(), b.issueDate(), b.dueDate(), b.amount(), b.currency(), actor(r));
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("id", id));
    }

    /** Raw CSV body: client_code,invoice_no,issue_date,due_date,amount,currency */
    @PostMapping(value = "/invoices/import", consumes = {"text/csv", "text/plain", "application/octet-stream"})
    MasterDataService.InvoiceImportSummary importInvoices(@RequestBody byte[] csv, HttpServletRequest r) {
        return master.importInvoices(new String(csv, StandardCharsets.UTF_8), actor(r));
    }

    @GetMapping("/invoices")
    List<Map<String, Object>> invoices(@RequestParam(required = false) Long clientId, @RequestParam(required = false) String status,
                                       @RequestParam(required = false) Integer limit) {
        return queries.invoices(clientId, status, limit);
    }

    @GetMapping("/invoices/{id}/ledger")
    List<Map<String, Object>> invoiceLedger(@PathVariable long id) {
        return queries.invoiceLedger(id);
    }

    // ---- bank imports
    /** Raw CSV body. Importing identical bytes again is a no-op that returns the original batch (alreadyImported=true). */
    @PostMapping(value = "/bank-imports", consumes = {"text/csv", "text/plain", "application/octet-stream"})
    ResponseEntity<BankImportService.Summary> importBank(@RequestBody byte[] csv, @RequestParam(defaultValue = "upload.csv") String fileName,
                                                         HttpServletRequest r) {
        BankImportService.Summary s = imports.importFile(fileName, csv, actor(r));
        return ResponseEntity.status(s.alreadyImported() ? HttpStatus.OK : HttpStatus.CREATED).body(s);
    }

    @GetMapping("/bank-imports/{id}")
    Map<String, Object> importBatch(@PathVariable long id) {
        return queries.importBatch(id);
    }

    @GetMapping("/bank-imports/{id}/rejects")
    List<Map<String, Object>> importRejects(@PathVariable long id) {
        return queries.importRejects(id);
    }

    // ---- runs
    @PostMapping("/runs")
    ResponseEntity<Map<String, Object>> startRun(@RequestBody(required = false) RunRequest b, HttpServletRequest r) {
        long id = runs.start(actor(r), b == null ? null : b.ruleConfigId());
        return ResponseEntity.accepted().body(Map.of("id", id, "status", "RUNNING"));
    }

    @PostMapping("/runs/{id}/resume")
    ResponseEntity<Map<String, Object>> resumeRun(@PathVariable long id, HttpServletRequest r) {
        runs.resume(id, actor(r));
        return ResponseEntity.accepted().body(Map.of("id", id, "status", "RUNNING"));
    }

    @GetMapping("/runs/{id}")
    Map<String, Object> run(@PathVariable long id) {
        Map<String, Object> run = new java.util.LinkedHashMap<>(queries.run(id));
        run.put("outcomes", queries.runOutcomeCounts(id));
        return run;
    }

    // ---- decisions & review
    @GetMapping("/decisions")
    List<Map<String, Object>> decisions(@RequestParam(required = false) Long runId, @RequestParam(required = false) String outcome,
                                        @RequestParam(required = false) Integer limit) {
        return queries.decisions(runId, outcome, limit);
    }

    @GetMapping("/decisions/{id}")
    Map<String, Object> decision(@PathVariable long id) {
        return queries.decision(id);
    }

    @GetMapping("/review-cases")
    List<Map<String, Object>> reviewCases(@RequestParam(required = false) String status, @RequestParam(required = false) Integer limit) {
        return queries.reviewCases(status, limit);
    }

    @PostMapping("/review-cases/{id}/resolution")
    ResponseEntity<Map<String, Object>> resolve(@PathVariable long id, @RequestBody ReviewService.Resolution b, HttpServletRequest r) {
        long decisionId = review.resolve(id, b, actor(r));
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("decisionId", decisionId));
    }

    // ---- reporting
    @GetMapping("/clients/{id}/balance")
    Map<String, Object> balance(@PathVariable long id) {
        return queries.balance(id);
    }

    @GetMapping("/audit-events")
    List<Map<String, Object>> audit(@RequestParam(required = false) String entityType, @RequestParam(required = false) Long entityId,
                                    @RequestParam(required = false) Long runId, @RequestParam(required = false) Integer limit) {
        return queries.audit(entityType, entityId, runId, limit);
    }

    // ---- rule configuration (versioned, immutable)
    @GetMapping("/rule-configs")
    List<Map<String, Object>> ruleConfigs() {
        return queries.ruleConfigs();
    }

    @PostMapping("/rule-configs")
    ResponseEntity<Map<String, Object>> createRuleConfig(@RequestBody RuleConfigRequest b, HttpServletRequest r) {
        RuleConfig c = RuleConfig.defaults();
        if (b.autoThreshold() != null) c = c.withAutoThreshold(b.autoThreshold());
        if (b.margin() != null) c = c.withMargin(b.margin());
        if (b.candidateCap() != null) c = c.withCandidateCap(b.candidateCap());
        if (b.multiInvoiceEnabled() != null) c = c.withMultiInvoice(b.multiInvoiceEnabled());
        if (b.fxEnabled() != null) c = c.withFx(b.fxEnabled());
        if (c.autoThreshold() < c.reviewThreshold()) throw new IllegalArgumentException("autoThreshold must be >= reviewThreshold (" + c.reviewThreshold() + ")");
        long id = ruleConfigs.save(c, actor(r), b.description() == null ? "via API" : b.description());
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("id", id));
    }
}
