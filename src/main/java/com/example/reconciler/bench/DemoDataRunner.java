package com.example.reconciler.bench;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Demo profile: loads a small synthetic dataset (all scenario types: exact references, typos, twin invoices, partial and
 * multi-invoice payments, overpayments, unknown payers, wrong currency ...) into an EMPTY database, without starting a run,
 * so the presenter clicks "Start run" in the web UI. Start with: mvn spring-boot:run -Dspring-boot.run.profiles=demo
 */
@Component
@Profile("demo")
public class DemoDataRunner implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoDataRunner.class);
    private final JdbcTemplate jdbc;
    private final int clients;

    public DemoDataRunner(JdbcTemplate jdbc, @Value("${demo.clients:60}") int clients) {
        this.jdbc = jdbc;
        this.clients = clients;
    }

    @Override
    public void run(String... args) {
        Integer existing = jdbc.queryForObject("SELECT count(*) FROM client", Integer.class);
        if (existing != null && existing > 0) {
            log.info("Demo data not loaded: the database already contains {} clients", existing);
            return;
        }
        Dataset ds = new SyntheticDataGenerator(7, false).generate(clients);
        DatasetLoader loader = new DatasetLoader(jdbc);
        loader.load(ds);
        loader.alignSequences();
        log.info("Demo data loaded: {} clients, {} invoices, {} payments. Open http://localhost:8080 and start a run.",
                ds.clients().size(), ds.invoices().size(), ds.payments().size());
    }
}
