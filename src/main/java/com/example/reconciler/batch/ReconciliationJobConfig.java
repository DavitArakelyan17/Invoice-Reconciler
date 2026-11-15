package com.example.reconciler.batch;

import java.util.List;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.ChunkOrientedStepBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Job definition. This is the ONLY class (with RunService) that touches Spring Batch's API, so a Batch version change is
 * confined to these imports. Job: resolveClientsStep -> reconcileClientsStep. Chunk sizes: step 1 = 500 payments per transaction,
 * step 2 = one page of clients per transaction, posting-threads pages per chunk (written in parallel).
 */
@Configuration
public class ReconciliationJobConfig {

    public static final String JOB_NAME = "reconciliationJob";

    @Bean
    public Step resolveClientsStep(JobRepository jobRepository, ResolveClients.Reader reader, ResolveClients.Processor processor,
                                   ResolveClients.Writer writer, @Value("${reconciler.batch.resolve-chunk-size:500}") int chunkSize) {
        return new ChunkOrientedStepBuilder<com.example.reconciler.engine.model.PaymentView, ResolveClients.Resolved>(
                "resolveClientsStep", jobRepository, chunkSize)
                .reader(reader).processor(processor).writer(writer).build();
    }

    @Bean
    public Step reconcileClientsStep(JobRepository jobRepository, ReconcileClients.Reader reader, ReconcileClients.Processor processor,
                                     ReconcileClients.Writer writer,
                                     @Value("${reconciler.batch.posting-threads:4}") int postingThreads) {
        return new ChunkOrientedStepBuilder<List<Long>, ReconcileClients.Batch>("reconcileClientsStep", jobRepository, Math.max(1, postingThreads))
                .reader(reader).processor(processor).writer(writer).build();
    }

    @Bean
    public Job reconciliationJob(JobRepository jobRepository, Step resolveClientsStep, Step reconcileClientsStep) {
        return new JobBuilder(JOB_NAME, jobRepository).start(resolveClientsStep).next(reconcileClientsStep).build();
    }
}
