package io.github.kangwooju.doclens.maintenance.config;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.sql.DataSource;

import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.configuration.support.JdbcDefaultBatchConfiguration;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.database.JdbcPagingItemReader;
import org.springframework.batch.infrastructure.item.database.Order;
import org.springframework.batch.infrastructure.item.database.builder.JdbcPagingItemReaderBuilder;
import org.springframework.batch.infrastructure.item.database.support.PostgresPagingQueryProvider;
import org.springframework.batch.infrastructure.item.file.FlatFileItemWriter;
import org.springframework.batch.infrastructure.item.file.builder.FlatFileItemWriterBuilder;
import org.springframework.batch.infrastructure.item.file.transform.PassThroughLineAggregator;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.batch.infrastructure.support.DatabaseType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.FileSystemResource;
import org.springframework.transaction.PlatformTransactionManager;

import io.github.kangwooju.doclens.maintenance.dto.StatusFileRequest;
import io.github.kangwooju.doclens.maintenance.dto.StatusRow;
import io.github.kangwooju.doclens.maintenance.helper.ReportFiles;
import io.github.kangwooju.doclens.maintenance.helper.StatusLineFormatter;
import io.github.kangwooju.doclens.maintenance.repository.StatusRowMapper;

/**
 * status 파일 모드 Spring Batch 설정, batch 스키마 JDBC JobRepository와 보고 Job
 * DB 종류를 고정해 시작 중 DB 연결 없음, reader와 writer는 ItemStream 등록을 위해 구체 타입으로 선언
 */
@Configuration
public class StatusBatchConfig extends JdbcDefaultBatchConfiguration {

    /** 보고 Job 이름, JobInstance 식별의 일부 */
    public static final String JOB_NAME = "statusReport";

    // page와 chunk 크기, 같아야 commit이 page 끝에 맞음
    private static final int CHUNK_SIZE = 1_000;

    // reader 질의 조각, 정렬 키는 USING으로 합친 build_id와 r의 stage
    private static final String SELECT = "build_id, stage, r.output_digest, r.item_count, r.byte_count, r.created_at AS receipt_at, b.pack_id, b.status, b.publication_sequence, b.published_at";

    private static final String FROM = "pipeline.verified_stage_results r JOIN pipeline.builds b USING (build_id)";

    private static final String WHERE = "b.created_at >= :windowFrom AND b.created_at < :windowTo";

    // 시작 중 메타데이터 조회 대신 고정한 DB 종류
    @Override
    protected String getDatabaseType() {

        return DatabaseType.POSTGRES
                .name();
    }

    // batch 스키마 표 이름 앞부분
    @Override
    protected String getTablePrefix() {

        return "batch.BATCH_";
    }

    /** 보고 파일 쓰기 뒤 이름 변경 */
    @Bean
    public Job statusReport(
            JobRepository jobRepository,
            Step statusStep,
            Step renameStep
    ) {

        return new JobBuilder(
                JOB_NAME,
                jobRepository
        )
                .start(statusStep)
                .next(renameStep)
                .build();
    }

    /** 1,000행 chunk마다 .part에 쓰고 위치를 저장하는 단계 */
    @Bean
    public Step statusStep(
            JobRepository jobRepository,
            PlatformTransactionManager transactionManager,
            JdbcPagingItemReader<StatusRow> statusReader,
            FlatFileItemWriter<String> statusWriter
    ) {

        return new StepBuilder(
                "statusStep",
                jobRepository
        )
                .<StatusRow, String>chunk(CHUNK_SIZE)
                .transactionManager(transactionManager)
                .reader(statusReader)
                .processor(StatusLineFormatter::format)
                .writer(statusWriter)
                .build();
    }

    /** .part를 완성 이름으로 바꾸는 단계, 이미 바뀌었으면 아무것도 안 함 */
    @Bean
    public Step renameStep(
            JobRepository jobRepository,
            PlatformTransactionManager transactionManager
    ) {

        return new StepBuilder(
                "renameStep",
                jobRepository
        )
                .tasklet((contribution, chunkContext) -> {
                    StatusFileRequest request = request(chunkContext
                            .getStepContext()
                            .getStepExecution()
                            .getJobParameters());
                    ReportFiles
                            .publish(
                                    request
                                            .partFile(),
                                    request
                                            .finalFile()
                            );

                    return RepeatStatus.FINISHED;
                })
                .transactionManager(transactionManager)
                .build();
    }

    /** (build_id, stage) keyset page reader, 재시작 때 저장한 마지막 키 다음부터 읽음 */
    @Bean
    @StepScope
    public JdbcPagingItemReader<StatusRow> statusReader(
            DataSource dataSource,
            @Value("#{stepExecution.jobParameters}") JobParameters parameters
    ) throws Exception {

        StatusFileRequest request = request(parameters);
        Map<String, Order> sortKeys = new LinkedHashMap<>();
        sortKeys
                .put(
                        "build_id",
                        Order.ASCENDING
                );
        sortKeys
                .put(
                        "stage",
                        Order.ASCENDING
                );
        PostgresPagingQueryProvider provider = new PostgresPagingQueryProvider();
        provider
                .setSelectClause(SELECT);
        provider
                .setFromClause(FROM);
        provider
                .setWhereClause(WHERE);
        provider
                .setSortKeys(sortKeys);

        return new JdbcPagingItemReaderBuilder<StatusRow>()
                .name("statusReader")
                .dataSource(dataSource)
                .queryProvider(provider)
                .parameterValues(Map
                        .of(
                                "windowFrom",
                                request
                                        .windowFrom()
                                        .atOffset(ZoneOffset.UTC),
                                "windowTo",
                                request
                                        .windowTo()
                                        .atOffset(ZoneOffset.UTC)
                        ))
                .pageSize(CHUNK_SIZE)
                .fetchSize(CHUNK_SIZE)
                .rowMapper(new StatusRowMapper())
                .saveState(true)
                .build();
    }

    /** .part 파일 writer, chunk commit 직전에 버퍼를 쓰고 재시작 때 저장한 위치로 자름 */
    @Bean
    @StepScope
    public FlatFileItemWriter<String> statusWriter(@Value("#{stepExecution.jobParameters}") JobParameters parameters) {

        return new FlatFileItemWriterBuilder<String>()
                .name("statusWriter")
                .resource(new FileSystemResource(request(parameters)
                        .partFile()))
                .lineAggregator(new PassThroughLineAggregator<>())
                .encoding("UTF-8")
                .lineSeparator("\n")
                .saveState(true)
                .transactional(true)
                .shouldDeleteIfExists(true)
                .append(false)
                .shouldDeleteIfEmpty(false)
                .forceSync(false)
                .build();
    }

    // Job 매개변수의 파일 모드 요청
    private static StatusFileRequest request(JobParameters parameters) {

        LocalDate reportDate = parameters
                .getLocalDate("reportDate");

        return new StatusFileRequest(
                reportDate,
                Math
                        .toIntExact(parameters
                                .getLong("windowDays")),
                Path
                        .of(parameters
                                .getString("out"))
        );
    }
}
