package io.github.kangwooju.doclens.pipeline.pack.batch;

import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.listener.StepExecutionListener;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.interceptor.DefaultTransactionAttribute;
import org.springframework.transaction.interceptor.TransactionAttribute;

import io.github.kangwooju.doclens.pipeline.global.transaction.TransactionExecutor;
import io.github.kangwooju.doclens.pipeline.pack.dto.ParsedArtifact;
import io.github.kangwooju.doclens.pipeline.pack.dto.SourceEntry;
import io.github.kangwooju.doclens.pipeline.pack.service.BuildService;

/**
 * Build Job documentBuild: parseStep(chunk 1) → sealStep → packWriteStep → uploadStep → markSucceededStep → pruneStep
 * 모든 Step은 재시작 때도 다시 돌고 DB 상태로 할 일을 정함, Batch 기록은 실행 순서와 이력
 * 전이는 명시 종료 코드 다음 `*` → fail(메타 저장 실패의 UNKNOWN 포함)
 */
@Configuration
public class BuildJobConfig {

    /** Job 이름 */
    public static final String JOB_NAME = "documentBuild";

    /** 식별 JobParameter, builds.job_key */
    public static final String JOB_KEY = "jobKey";

    /** 비식별 JobParameter, 요청의 expectedPublicationSequence */
    public static final String EXPECTED = "expectedPublicationSequence";

    // chunk 트랜잭션 격리 수준, A의 TransactionExecutor 쓰기 트랜잭션과 같은 READ_COMMITTED
    private static final TransactionAttribute CHUNK_TRANSACTION = readCommitted();

    private static final String COMPLETED = "COMPLETED";
    private static final String ANY = "*";

    @Bean
    public Job documentBuild(
            JobRepository jobRepository,
            Step parseStep,
            Step sealStep,
            Step packWriteStep,
            Step uploadStep,
            Step markSucceededStep,
            Step pruneStep
    ) {

        return new JobBuilder(
                JOB_NAME,
                jobRepository
        )
                .start(parseStep)
                .on(ParseStepItems.EXIT_RUNNING)
                .fail()
                .from(parseStep)
                .on(ParseStepItems.EXIT_TERMINAL)
                .end()
                .from(parseStep)
                .on(COMPLETED)
                .to(sealStep)
                .from(parseStep)
                .on(ANY)
                .fail()
                .from(sealStep)
                .on(BuildTasklets.EXIT_SEALED)
                .to(packWriteStep)
                .from(sealStep)
                .on(COMPLETED)
                .to(packWriteStep)
                .from(sealStep)
                .on(ParseStepItems.EXIT_RUNNING)
                .fail()
                .from(sealStep)
                .on(ParseStepItems.EXIT_TERMINAL)
                .end()
                .from(sealStep)
                .on(ANY)
                .fail()
                .from(packWriteStep)
                .on(ParseStepItems.EXIT_TERMINAL)
                .end()
                .from(packWriteStep)
                .on(COMPLETED)
                .to(uploadStep)
                .from(packWriteStep)
                .on(ANY)
                .fail()
                .from(uploadStep)
                .on(COMPLETED)
                .to(markSucceededStep)
                .from(uploadStep)
                .on(ANY)
                .fail()
                .from(markSucceededStep)
                .on(COMPLETED)
                .to(pruneStep)
                .from(markSucceededStep)
                .on(ANY)
                .fail()
                .from(pruneStep)
                .on(COMPLETED)
                .end()
                .from(pruneStep)
                .on(ANY)
                .fail()
                .end()
                .build();
    }

    /** 문서마다 chunk 트랜잭션 하나, 산출물 INSERT와 Step 실행 기록을 함께 커밋 */
    @Bean
    public Step parseStep(
            JobRepository jobRepository,
            PlatformTransactionManager transactionManager,
            ParseStepItems parseStepItems
    ) {

        return new StepBuilder(
                "parseStep",
                jobRepository
        )
                .<SourceEntry, ParsedArtifact>chunk(1)
                .transactionManager(transactionManager)
                .transactionAttribute(CHUNK_TRANSACTION)
                .reader(parseStepItems)
                .processor(parseStepItems)
                .writer(parseStepItems)
                .listener((StepExecutionListener) parseStepItems)
                .allowStartIfComplete(true)
                .build();
    }

    /** Step 실행마다 새 인스턴스, 반환 타입이 구현 클래스라 프록시가 ItemStream을 드러냄 */
    @Bean
    @StepScope
    public ParseStepItems parseStepItems(
            @Value("#{jobParameters['" + JOB_KEY + "']}") String jobKey,
            BuildRunRegistry buildRunRegistry,
            BuildService buildService,
            BuildWork buildWork,
            TransactionExecutor transactionExecutor
    ) {

        return new ParseStepItems(
                buildRunRegistry
                        .get(jobKey),
                buildService,
                buildWork,
                transactionExecutor
        );
    }

    /** 봉인 tasklet Step, 결과 상태가 종료 코드 */
    @Bean
    public Step sealStep(
            JobRepository jobRepository,
            BuildTasklets buildTasklets
    ) {

        return tasklet(
                "sealStep",
                jobRepository,
                buildTasklets::seal
        );
    }

    /** Pack 채택 또는 작성과 게시 tasklet Step */
    @Bean
    public Step packWriteStep(
            JobRepository jobRepository,
            BuildTasklets buildTasklets
    ) {

        return tasklet(
                "packWriteStep",
                jobRepository,
                buildTasklets::packWrite
        );
    }

    /** 객체 저장소 업로드 tasklet Step */
    @Bean
    public Step uploadStep(
            JobRepository jobRepository,
            BuildTasklets buildTasklets
    ) {

        return tasklet(
                "uploadStep",
                jobRepository,
                buildTasklets::upload
        );
    }

    /** SUCCEEDED와 발행 번호 기록 tasklet Step */
    @Bean
    public Step markSucceededStep(
            JobRepository jobRepository,
            BuildTasklets buildTasklets
    ) {

        return tasklet(
                "markSucceededStep",
                jobRepository,
                buildTasklets::markSucceeded
        );
    }

    /** 오래된 Pack 파일 정리 tasklet Step */
    @Bean
    public Step pruneStep(
            JobRepository jobRepository,
            BuildTasklets buildTasklets
    ) {

        return tasklet(
                "pruneStep",
                jobRepository,
                buildTasklets::prune
        );
    }

    // 트랜잭션 매니저를 주지 않는 tasklet Step(6.0 기본 Resourceless), 안의 TransactionExecutor가 A와 같은 범위로 트랜잭션을 엶
    private static Step tasklet(
            String name,
            JobRepository jobRepository,
            Tasklet tasklet
    ) {

        return new StepBuilder(
                name,
                jobRepository
        )
                .tasklet(tasklet)
                .allowStartIfComplete(true)
                .build();
    }

    // READ_COMMITTED 격리 수준의 기본 트랜잭션 속성
    private static TransactionAttribute readCommitted() {

        DefaultTransactionAttribute attribute = new DefaultTransactionAttribute();
        attribute
                .setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);

        return attribute;
    }
}
