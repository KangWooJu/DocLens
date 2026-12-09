package io.github.kangwooju.doclens.maintenance.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.JobExecutionException;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.stereotype.Service;

import io.github.kangwooju.doclens.maintenance.config.StatusBatchConfig;
import io.github.kangwooju.doclens.maintenance.dto.StatusFileReport;
import io.github.kangwooju.doclens.maintenance.dto.StatusFileRequest;
import io.github.kangwooju.doclens.maintenance.exception.UsageException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * status 파일 모드, Spring Batch arm
 * JobRepository를 먼저 보고 실행 중으로 남은 실행은 recover 뒤 start, start는 같은 JobInstance를 재시작
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StatusFileService {

    private final JobRepository jobRepository;

    private final JobOperator jobOperator;

    private final Job statusReport;

    /** 보고 파일 작성, 인스턴스가 없거나 끝났고 완성 파일이 있으면 그대로 둠 */
    public StatusFileReport write(StatusFileRequest request) {

        Path target = request
                .finalFile();
        StatusFileReport report = new StatusFileReport(
                "status",
                target
                        .toString()
        );
        JobParameters parameters = new JobParametersBuilder()
                .addLocalDate(
                        "reportDate",
                        request
                                .reportDate(),
                        true
                )
                .addLong(
                        "windowDays",
                        (long) request
                                .windowDays(),
                        true
                )
                .addString(
                        "out",
                        request
                                .out()
                                .toString(),
                        false
                )
                .toJobParameters();
        JobExecution last = jobRepository
                .getLastJobExecution(
                        StatusBatchConfig.JOB_NAME,
                        parameters
                );
        BatchStatus status = last == null ? null : last
                .getStatus();

        if (last != null && !request
                .out()
                .toString()
                .equals(last
                        .getJobParameters()
                        .getString("out"))) {
            throw new UsageException("--out differs from the earlier run of this report: " + last
                    .getJobParameters()
                    .getString("out"));
        }

        if (last != null && last
                .isRunning()) {
            long started = System
                    .nanoTime();
            jobOperator
                    .recover(last);
            log
                    .info(
                            "stage=RECOVER millis={}",
                            TimeUnit.NANOSECONDS
                                    .toMillis(System
                                            .nanoTime() - started)
                    );
        } else if (status == null || status == BatchStatus.COMPLETED) {
            if (Files
                    .exists(target)) {
                log
                        .info("status reused=true");

                return report;
            }

            if (status == BatchStatus.COMPLETED) {
                throw new IllegalStateException("statusReport is COMPLETED but " + target + " is missing");
            }
        } else if (status == BatchStatus.ABANDONED || status == BatchStatus.UNKNOWN) {
            throw new IllegalStateException("last statusReport execution is " + status + ", manual action needed");
        }

        start(parameters);

        return report;
    }

    // Job 시작 또는 같은 JobInstance 재시작, COMPLETED가 아니면 IllegalStateException
    private void start(JobParameters parameters) {

        try {
            JobExecution execution = jobOperator
                    .start(
                            statusReport,
                            parameters
                    );

            if (execution
                    .getStatus() != BatchStatus.COMPLETED) {
                throw new IllegalStateException("statusReport ended " + execution
                        .getStatus());
            }
        } catch (JobExecutionException exception) {
            throw new IllegalStateException(
                    "statusReport did not start",
                    exception
            );
        }
    }
}
