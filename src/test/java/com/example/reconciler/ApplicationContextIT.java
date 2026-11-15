package com.example.reconciler;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

class ApplicationContextIT extends AbstractPostgresIT {

    @Autowired JdbcTemplate jdbc;

    @Test
    void contextLoadsAndFlywayRan() {
        Integer applied = jdbc.queryForObject(
                "SELECT count(*) FROM flyway_schema_history WHERE success", Integer.class);
        assertThat(applied).isGreaterThanOrEqualTo(1);
    }

    @Test
    void springBatchMetadataTablesExist() {
        Integer n = jdbc.queryForObject(
                "SELECT count(*) FROM information_schema.tables WHERE table_name = 'batch_job_instance'",
                Integer.class);
        assertThat(n).isEqualTo(1);
    }
}
