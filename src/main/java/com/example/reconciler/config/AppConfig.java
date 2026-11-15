package com.example.reconciler.config;

import java.time.Clock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class AppConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    /** One worker thread: runs are executed one at a time, which also matches the "one active run" database rule. */
    @Bean(destroyMethod = "shutdown")
    public ExecutorService reconciliationExecutor() {
        return Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "reconciliation-run");
            t.setDaemon(false);
            return t;
        });
    }
}
