package io.github.kangwooju.doclens.pipeline.pack.facade;

import static io.github.kangwooju.doclens.pipeline.pack.helper.StageLogHelper.stageEnd;
import static io.github.kangwooju.doclens.pipeline.pack.helper.StageLogHelper.stageStart;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.InvalidJobParametersException;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobExecutionAlreadyRunningException;
import org.springframework.batch.core.launch.JobInstanceAlreadyCompleteException;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.launch.JobRestartException;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.FatalStepExecutionException;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.core.pack.writer.PackWriter;
import io.github.kangwooju.doclens.pipeline.chunk.service.ChunkService;
import io.github.kangwooju.doclens.pipeline.collected.dto.ObjectRef;
import io.github.kangwooju.doclens.pipeline.collected.dto.ProcessRequest;
import io.github.kangwooju.doclens.pipeline.collected.dto.ProcessingReceipt;
import io.github.kangwooju.doclens.pipeline.collected.service.CollectedRunService;
import io.github.kangwooju.doclens.pipeline.global.transaction.TransactionExecutor;
import io.github.kangwooju.doclens.pipeline.pack.batch.BuildJobConfig;
import io.github.kangwooju.doclens.pipeline.pack.batch.BuildRunRegistry;
import io.github.kangwooju.doclens.pipeline.pack.batch.BuildWork;
import io.github.kangwooju.doclens.pipeline.pack.batch.BuildRunRegistry.BuildRun;
import io.github.kangwooju.doclens.pipeline.pack.dto.ArtifactRow;
import io.github.kangwooju.doclens.pipeline.pack.dto.BuildRequest;
import io.github.kangwooju.doclens.pipeline.pack.dto.BuildResult;
import io.github.kangwooju.doclens.pipeline.pack.dto.BuildRow;
import io.github.kangwooju.doclens.pipeline.pack.dto.BuildState;
import io.github.kangwooju.doclens.pipeline.pack.dto.ExportTarget;
import io.github.kangwooju.doclens.pipeline.pack.dto.PackRecord;
import io.github.kangwooju.doclens.pipeline.pack.dto.ProcessingConfig;
import io.github.kangwooju.doclens.pipeline.pack.dto.SourceEntry;
import io.github.kangwooju.doclens.pipeline.pack.dto.SourceRead;
import io.github.kangwooju.doclens.pipeline.pack.exception.BuildFailedException;
import io.github.kangwooju.doclens.pipeline.pack.exception.BuildNeedsReviewException;
import io.github.kangwooju.doclens.pipeline.pack.exception.BuildNotExportableException;
import io.github.kangwooju.doclens.pipeline.pack.exception.BuildPendingException;
import io.github.kangwooju.doclens.pipeline.pack.exception.PublicationConflictException;
import io.github.kangwooju.doclens.pipeline.pack.service.BuildService;
import io.github.kangwooju.doclens.pipeline.pack.service.PackExportService;
import io.github.kangwooju.doclens.pipeline.pack.service.ProcessingConfigService;
import io.github.kangwooju.doclens.pipeline.pack.service.PublicationService;
import io.github.kangwooju.doclens.pipeline.pack.type.BuildStatus;
import io.github.kangwooju.doclens.pipeline.pack.type.SourceReadOutcome;
import io.github.kangwooju.doclens.pipeline.parse.dto.SourceDocument;
import io.github.kangwooju.doclens.pipeline.parse.service.DocumentParseService;
import lombok.RequiredArgsConstructor;

/**
 * 원본에서 Pack까지의 순서와 트랜잭션 범위
 * 같은 요청을 다시 보내면 산출물이 없는 문서부터 이어 감
 * 단계마다 `stage=<이름> buildId=<id> start`와 `end ms=<n>` 로그 한 줄씩, 측정 하네스가 읽음
 */
@Component
@RequiredArgsConstructor
public class PackBuildFacade {

    // Build 행이 생기기 전 단계 로그의 buildId 자리
    private static final String NO_BUILD = "-";

    private final ProcessingConfigService processingConfigService;
    private final BuildService buildService;
    private final PackExportService packExportService;
    private final TransactionExecutor transactionExecutor;
    private final CollectedRunService collectedRunService;
    private final PublicationService publicationService;
    private final BuildWork buildWork;
    private final BuildRunRegistry buildRunRegistry;
    private final JobOperator jobOperator;
    private final JobRepository jobRepository;
    private final Job documentBuild;

    // readyRun마다 처리 하나, 인스턴스 하나 기준이고 항목이 readyRun마다 하나라 하루 하나씩 늘어남, 인스턴스가 둘이 되면 PostgreSQL advisory lock
    private final ConcurrentMap<String, Object> inFlight = new ConcurrentHashMap<>();

    // job_key마다 Job 실행 하나, 같은 JobInstance의 동시 start 경쟁을 JVM 안에서 없앰(인스턴스 하나 기준)
    // ponytail: 항목이 Build마다 하나라 계속 늘어남, 인스턴스가 둘이 되거나 Build가 많아지면 PostgreSQL advisory lock
    private final ConcurrentMap<String, Object> jobLocks = new ConcurrentHashMap<>();

    /**
     * contracts processRequest 하나를 요청 스레드에서 Build, Export, 발행까지 처리하고 receipt 반환
     * 같은 readyRun 요청은 한 번에 하나, 같은 본문 재전송은 같은 Build의 receipt
     * 결과가 RUNNING, NEEDS_REVIEW, FAILED이면 결과별 예외, 발행 번호 불일치는 PublicationConflictException
     */
    public ProcessingReceipt process(String processRequestJson) {

        ProcessRequest processRequest = collectedRunService
                .processRequest(processRequestJson);
        Object lock = inFlight
                .computeIfAbsent(
                        processRequest
                                .readyRunId(),
                        readyRunId -> new Object()
                );

        synchronized (lock) {
            long started = stageStart(
                    "VALIDATE_REQUEST",
                    NO_BUILD
            );
            BuildRequest request = collectedRunService
                    .requests(
                            processRequest
                                    .body(),
                            processRequest
                                    .processingConfigHash()
                    )
                    .getFirst();
            stageEnd(
                    "VALIDATE_REQUEST",
                    NO_BUILD,
                    started,
                    " docs=" + request
                            .sources()
                            .size()
            );
            BuildResult result = build(
                    request,
                    processRequest
                            .expectedPublicationSequence()
            );

            return receipt(
                    request,
                    published(result)
            );
        }
    }

    /** project와 정확 버전의 최신 publication manifest canonical JSON, 객체가 없으면 같은 bytes로 게시, 발행이 없으면 빈 값 */
    public Optional<String> latestPublication(
            String project,
            String exactVersion
    ) {

        return transactionExecutor
                .write(() -> publicationService
                        .latest(
                                project,
                                exactVersion
                        ))
                .map(published -> {
                    publicationService
                            .ensureManifest(published);

                    return publicationService
                            .manifest(published);
                });
    }

    /** 지금 JVM이 적용할 처리 설정 hash */
    public String processingConfigHash() {

        return processingConfigService
                .current(
                        DocumentParseService.PARSER_POLICY_VERSION,
                        ChunkService.CHUNKER_POLICY_VERSION
                )
                .hash();
    }

    /** ingest 뒤 봉인됐거나 이미 성공한 Build면 export까지, 같은 요청 재전송은 재개, 발행 번호는 확인 없이 다음 번호 */
    public BuildResult build(BuildRequest request) {

        return build(
                request,
                null
        );
    }

    /**
     * ingest 뒤 봉인됐거나 이미 성공한 Build면 export까지, 같은 요청 재전송은 재개
     * SUCCEEDED 기록은 Pack의 현재 최대 발행 번호(없으면 0)가 expected일 때만, 다르면 Build를 SEALED로 두고 PublicationConflictException
     * expected가 null이면 확인 없이 다음 번호, 이미 성공한 Build는 다시 확인하지 않음
     */
    public BuildResult build(
            BuildRequest request,
            Long expected
    ) {

        ProcessingConfig config = processingConfigService
                .requireMatching(
                        request
                                .processingConfigHash(),
                        DocumentParseService.PARSER_POLICY_VERSION,
                        ChunkService.CHUNKER_POLICY_VERSION
                );
        // A처럼 START 시작 로그 뒤 요청 검증, 잘못된 요청은 같은 로그와 예외
        long startStarted = stageStart(
                "START",
                NO_BUILD
        );
        String jobKey = buildService
                .jobKey(
                        request,
                        config
                );
        Object lock = jobLocks
                .computeIfAbsent(
                        jobKey,
                        key -> new Object()
                );

        synchronized (lock) {
            BuildState state = transactionExecutor
                    .write(() -> buildService
                            .start(
                                    request,
                                    config
                            ));
            stageEnd(
                    "START",
                    state
                            .build()
                            .buildId(),
                    startStarted,
                    " pending=" + state
                            .pending()
                            .size()
            );

            return switch (state
                    .build()
                    .status()) {
                case RUNNING, SEALED -> runJob(
                        jobKey,
                        new BuildRun(
                                request,
                                state,
                                expected
                        )
                );
                case SUCCEEDED -> succeeded(state
                        .build()
                        .buildId());
                case NEEDS_REVIEW, FAILED -> result(state);
            };
        }
    }

    // 죽은 실행 정리 뒤 documentBuild Job을 요청 스레드에서 동기 실행, 끝난 뒤 Build 상태가 결과
    private BuildResult runJob(
            String jobKey,
            BuildRun run
    ) {

        UUID buildId = run
                .state()
                .build()
                .buildId();
        JobParametersBuilder parameters = new JobParametersBuilder()
                .addString(
                        BuildJobConfig.JOB_KEY,
                        jobKey
                );

        if (run
                .expected() != null) {
            parameters
                    .addLong(
                            BuildJobConfig.EXPECTED,
                            run
                                    .expected(),
                            false
                    );
        }

        JobParameters jobParameters = parameters
                .toJobParameters();
        recoverStale(
                buildId,
                jobParameters
        );
        buildRunRegistry
                .put(
                        jobKey,
                        run
                );

        try {
            rethrowFailure(jobOperator
                    .start(
                            documentBuild,
                            jobParameters
                    ));
        } catch (JobInstanceAlreadyCompleteException exception) {
            BuildResult current = result(buildId);

            if (current
                    .status() == BuildStatus.SUCCEEDED) {
                return succeeded(buildId);
            }

            return current;
        } catch (JobExecutionAlreadyRunningException exception) {
            throw new BuildPendingException(buildId
                    .toString());
        } catch (JobRestartException | InvalidJobParametersException exception) {
            throw new IllegalStateException(
                    "cannot start build job " + jobKey,
                    exception
            );
        } finally {
            buildRunRegistry
                    .remove(jobKey);
        }

        return result(buildId);
    }

    // 실행 중 상태로 남은 마지막 실행은 죽은 프로세스의 것, job_key 잠금 안이라 이 JVM에서 돌 수 없음(인스턴스 하나 기준)
    private void recoverStale(
            UUID buildId,
            JobParameters jobParameters
    ) {

        JobExecution last = jobRepository
                .getLastJobExecution(
                        BuildJobConfig.JOB_NAME,
                        jobParameters
                );

        if (last == null || !last
                .isRunning()) {
            return;
        }

        long recoverStarted = stageStart(
                "RECOVER",
                buildId
        );
        jobOperator
                .recover(last);
        stageEnd(
                "RECOVER",
                buildId,
                recoverStarted,
                " recovered=1"
        );
    }

    // 실패한 실행의 첫 Step 예외를 그대로, chunk Step이 감싼 FatalStepExecutionException은 원인으로
    private static void rethrowFailure(JobExecution execution) {

        if (execution
                .getStatus() != BatchStatus.FAILED) {
            return;
        }

        List<Throwable> failures = new ArrayList<>();

        for (StepExecution step : execution
                .getStepExecutions()) {
            failures
                    .addAll(step
                            .getFailureExceptions());
        }

        failures
                .addAll(execution
                        .getFailureExceptions());

        if (failures
                .isEmpty()) {
            return;
        }

        Throwable failure = failures
                .getFirst();

        while (failure instanceof FatalStepExecutionException && failure
                .getCause() != null) {
            failure = failure
                    .getCause();
        }

        if (failure instanceof RuntimeException runtime) {
            throw runtime;
        }

        if (failure instanceof Error error) {
            throw error;
        }

        throw new IllegalStateException(
                "build job failed",
                failure
        );
    }

    // 이미 성공한 Build, 게시 객체 확인과 정리 뒤 기존 결과
    private BuildResult succeeded(UUID buildId) {

        BuildRow build = transactionExecutor
                .write(() -> buildService
                        .exportTarget(buildId))
                .build();
        packExportService
                .verifyRecorded(build);
        packExportService
                .prune(build);

        return result(buildId);
    }

    // compare:a-only begin, 기존 시험이 직접 부르는 A 경로(ingest, export), B jar의 Build 경로에서는 쓰지 않음
    /**
     * 봉인된 Build를 원본 없이 PostgreSQL만 읽어 Pack으로 게시
     * RUNNING은 그대로 반환, 보류, 실패, 없는 Build는 BuildNotExportableException, 성공한 Build는 게시 객체 확인과 정리 뒤 기존 결과
     */
    public BuildResult export(UUID buildId) {

        return export(
                buildId,
                null
        );
    }

    // 봉인된 Build의 Export, SUCCEEDED 기록은 expected 발행 번호 확인 뒤
    private BuildResult export(
            UUID buildId,
            Long expected
    ) {

        ExportTarget target = transactionExecutor
                .write(() -> buildService
                        .exportTarget(buildId));
        BuildRow build = target
                .build();

        switch (build
                .status()) {
            case RUNNING -> {
                return result(buildId);
            }
            case NEEDS_REVIEW, FAILED -> throw new BuildNotExportableException(
                    buildId
                            .toString(),
                    "status " + build
                            .status()
            );
            case SUCCEEDED -> {
                packExportService
                        .verifyRecorded(build);
                packExportService
                        .prune(build);

                return result(buildId);
            }
            case SEALED -> {
                return exportSealed(
                        target,
                        expected
                );
            }
        }

        throw new IllegalStateException("unknown status " + build
                .status());
    }

    /**
     * Build 시작 또는 재개, 산출물 없는 문서만 PARSE와 CHUNK, 모두 있으면 봉인
     * 남은 문서가 있으면 include와 xref 제목 재료인 AsciiDoc 쪽을 먼저 모두 읽고 하나라도 객체가 없으면 어떤 문서도 파싱하지 않고 RUNNING 그대로 반환
     * 처리 설정 hash가 다르면 DB에 쓰기 전에 ProcessingConfigMismatchException
     */
    public BuildResult ingest(BuildRequest request) {

        ProcessingConfig config = processingConfigService
                .requireMatching(
                        request
                                .processingConfigHash(),
                        DocumentParseService.PARSER_POLICY_VERSION,
                        ChunkService.CHUNKER_POLICY_VERSION
                );
        long startStarted = stageStart(
                "START",
                NO_BUILD
        );
        BuildState state = transactionExecutor
                .write(() -> buildService
                        .start(
                                request,
                                config
                        ));
        stageEnd(
                "START",
                state
                        .build()
                        .buildId(),
                startStarted,
                " pending=" + state
                        .pending()
                        .size()
        );

        if (state
                .build()
                .status() != BuildStatus.RUNNING) {
            return result(state);
        }

        UUID buildId = state
                .build()
                .buildId();
        Map<String, SourceDocument> inputs = new HashMap<>();
        // 파싱 전에 읽은 원본, 남은 문서 차례에 다시 읽지 않도록 documentId로 찾음
        Map<String, SourceDocument> readDocuments = new HashMap<>();

        if (!state
                .pending()
                .isEmpty()) {
            List<SourceEntry> parseInputs = buildWork
                    .parseInputs(request);
            long readStarted = stageStart(
                    "READ_SOURCES",
                    buildId
            );
            List<SourceRead> reads = buildService
                    .readSources(
                            state
                                    .build(),
                            parseInputs
                    );
            stageEnd(
                    "READ_SOURCES",
                    buildId,
                    readStarted,
                    " reads=" + parseInputs
                            .size() + " pending=" + state
                            .pending()
                            .size()
            );

            // 모두 읽은 뒤 입력 순서대로 판정, 먼저 나온 객체 없음 또는 hash 불일치가 결과
            for (int index = 0; index < parseInputs
                    .size(); index++) {
                SourceEntry input = parseInputs
                        .get(index);
                SourceRead read = reads
                        .get(index);

                if (read
                        .outcome() == SourceReadOutcome.MISSING) {
                    return result(state);
                }

                if (read
                        .outcome() == SourceReadOutcome.HASH_MISMATCH) {
                    return fail(
                            state,
                            input
                    );
                }

                inputs
                        .put(
                                input
                                        .canonicalUrl(),
                                read
                                        .document()
                        );
                readDocuments
                        .put(
                                input
                                        .documentId(),
                                read
                                        .document()
                        );
            }
        }

        long parseStarted = stageStart(
                "PARSE_CHUNK",
                buildId
        );
        int parsed = 0;

        for (SourceEntry source : state
                .pending()) {
            SourceDocument document = readDocuments
                    .get(source
                            .documentId());
            SourceRead read = document != null ? new SourceRead(
                    SourceReadOutcome.READ,
                    document
            ) : buildService
                    .readSource(
                            state
                                    .build(),
                            source
                    );

            if (read
                    .outcome() == SourceReadOutcome.MISSING) {
                continue;
            }

            if (read
                    .outcome() == SourceReadOutcome.HASH_MISMATCH) {
                return fail(
                        state,
                        source
                );
            }

            ArtifactRow artifact = buildWork
                    .artifact(
                            read,
                            inputs
                    );

            transactionExecutor
                    .write(() -> {
                        buildService
                                .saveArtifact(
                                        state
                                                .build()
                                                .buildId(),
                                        source
                                                .documentId(),
                                        artifact
                                );

                        return null;
                    });
            parsed++;
        }

        stageEnd(
                "PARSE_CHUNK",
                buildId,
                parseStarted,
                " docs=" + parsed
        );
        long sealStarted = stageStart(
                "SEAL",
                buildId
        );
        transactionExecutor
                .write(() -> buildService
                        .seal(buildId));
        stageEnd(
                "SEAL",
                buildId,
                sealStarted,
                ""
        );

        return result(state);
    }

    // 봉인된 Build의 Pack 채택 또는 작성, 게시, 업로드, SUCCEEDED 기록, 정리
    private BuildResult exportSealed(
            ExportTarget target,
            Long expected
    ) {

        BuildRow build = target
                .build();

        if (target
                .chunkReceipt()
                .byteCount() > PackWriter.MAX_PACK_BYTES) {
            throw new BuildNotExportableException(
                    build
                            .buildId()
                            .toString(),
                    "CHUNK artifacts exceed the pack size limit"
            );
        }

        UUID buildId = build
                .buildId();
        PackRecord pack = packExportService
                .findPublished(target);

        if (pack != null) {
            stageEnd(
                    "PACK_WRITE",
                    buildId,
                    System
                            .nanoTime(),
                    " bytes=" + pack
                            .sizeBytes() + " adopted=true"
            );
        } else {
            long writeStarted = stageStart(
                    "PACK_WRITE",
                    buildId
            );
            pack = packExportService
                    .publish(
                            build,
                            packExportService
                                    .write(target)
                    );
            stageEnd(
                    "PACK_WRITE",
                    buildId,
                    writeStarted,
                    " bytes=" + pack
                            .sizeBytes() + " adopted=false"
            );
        }

        long uploadStarted = stageStart(
                "UPLOAD",
                buildId
        );
        packExportService
                .upload(pack);
        stageEnd(
                "UPLOAD",
                buildId,
                uploadStarted,
                ""
        );
        long markStarted = stageStart(
                "MARK_SUCCEEDED",
                buildId
        );
        boolean marked = buildWork
                .markSucceeded(
                        target,
                        pack,
                        expected
                );
        stageEnd(
                "MARK_SUCCEEDED",
                buildId,
                markStarted,
                ""
        );
        ExportTarget succeeded = transactionExecutor
                .write(() -> buildService
                        .exportTarget(build
                                .buildId()));

        // 바뀌지 않았는데 SUCCEEDED면 같은 Build를 먼저 끝낸 다른 요청의 재생, SEALED면 발행 번호 불일치
        if (!marked && succeeded
                .build()
                .status() != BuildStatus.SUCCEEDED) {
            throw new PublicationConflictException(
                    build
                            .buildId()
                            .toString(),
                    expected
            );
        }

        long pruneStarted = stageStart(
                "PRUNE",
                buildId
        );
        packExportService
                .prune(succeeded
                        .build());
        stageEnd(
                "PRUNE",
                buildId,
                pruneStarted,
                ""
        );

        return result(build
                .buildId());
    }

    // compare:a-only end

    // SUCCEEDED Build의 행, 그 밖 상태는 결과별 예외
    private BuildRow published(BuildResult result) {

        String buildId = result
                .buildId()
                .toString();

        switch (result
                .status()) {
            case SUCCEEDED -> {
                return transactionExecutor
                        .write(() -> buildService
                                .exportTarget(result
                                        .buildId()))
                        .build();
            }
            case RUNNING -> throw new BuildPendingException(buildId);
            case NEEDS_REVIEW -> throw new BuildNeedsReviewException(
                    buildId,
                    result
                            .holds()
                            .size()
            );
            case FAILED -> throw new BuildFailedException(
                    buildId,
                    result
                            .failureReason()
            );
            case SEALED -> throw new IllegalStateException("build " + buildId + " is still sealed after export");
        }

        throw new IllegalStateException("unknown status " + result
                .status());
    }

    // 발행한 Build의 manifest 게시 뒤 receipt, 활성화 작업은 아직 없어 null
    private ProcessingReceipt receipt(
            BuildRequest request,
            BuildRow published
    ) {

        long started = stageStart(
                "MANIFEST",
                published
                        .buildId()
        );
        ObjectRef manifest = publicationService
                .ensureManifest(published);
        stageEnd(
                "MANIFEST",
                published
                        .buildId(),
                started,
                ""
        );

        return new ProcessingReceipt(
                request
                        .runInputSnapshotHash(),
                List
                        .of(new ProcessingReceipt.ProjectionResult(
                                new ProcessingReceipt.PackScope(
                                        request
                                                .project(),
                                        request
                                                .exactVersion(),
                                        request
                                                .applicability()
                                ),
                                BuildStatus.SUCCEEDED
                                        .name(),
                                published
                                        .buildId(),
                                published
                                        .buildId(),
                                null
                        )),
                manifest
        );
    }

    // compare:a-only begin
    // 원본 bytes가 rawSha256과 달라 Build 실패 기록 뒤 현재 상태
    private BuildResult fail(
            BuildState state,
            SourceEntry source
    ) {

        transactionExecutor
                .write(() -> {
                    buildWork
                            .fail(
                                    state
                                            .build()
                                            .buildId(),
                                    source
                            );

                    return null;
                });

        return result(state);
    }

    // compare:a-only end

    // 시작 결과의 현재 Build 상태
    private BuildResult result(BuildState state) {

        return result(state
                .build()
                .buildId());
    }

    // 현재 Build 상태
    private BuildResult result(UUID buildId) {

        return transactionExecutor
                .write(() -> buildService
                        .result(buildId));
    }
}
