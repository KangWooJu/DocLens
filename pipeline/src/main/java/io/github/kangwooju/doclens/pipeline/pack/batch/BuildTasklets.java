package io.github.kangwooju.doclens.pipeline.pack.batch;

import static io.github.kangwooju.doclens.pipeline.pack.helper.StageLogHelper.stageEnd;
import static io.github.kangwooju.doclens.pipeline.pack.helper.StageLogHelper.stageStart;

import java.util.UUID;

import org.springframework.batch.core.ExitStatus;
import org.springframework.batch.core.scope.context.ChunkContext;
import org.springframework.batch.core.step.StepContribution;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.core.pack.writer.PackWriter;
import io.github.kangwooju.doclens.pipeline.global.transaction.TransactionExecutor;
import io.github.kangwooju.doclens.pipeline.pack.batch.BuildRunRegistry.BuildRun;
import io.github.kangwooju.doclens.pipeline.pack.dto.BuildRow;
import io.github.kangwooju.doclens.pipeline.pack.dto.ExportTarget;
import io.github.kangwooju.doclens.pipeline.pack.dto.PackRecord;
import io.github.kangwooju.doclens.pipeline.pack.exception.BuildNotExportableException;
import io.github.kangwooju.doclens.pipeline.pack.exception.PublicationConflictException;
import io.github.kangwooju.doclens.pipeline.pack.service.BuildService;
import io.github.kangwooju.doclens.pipeline.pack.service.PackExportService;
import io.github.kangwooju.doclens.pipeline.pack.type.BuildStatus;
import lombok.RequiredArgsConstructor;

/**
 * 봉인, Pack 쓰기, 업로드, SUCCEEDED 기록, 정리 tasklet
 * 매 실행 다시 돌고(allowStartIfComplete) DB 상태와 파일, 객체를 A처럼 다시 확인
 * 트랜잭션은 tasklet이 아니라 TransactionExecutor가 A와 같은 범위로 엶
 */
@Component
@RequiredArgsConstructor
public class BuildTasklets {

    /** 봉인 뒤 SEALED, export로 */
    public static final String EXIT_SEALED = "SEALED";

    private final BuildRunRegistry buildRunRegistry;
    private final BuildWork buildWork;
    private final BuildService buildService;
    private final PackExportService packExportService;
    private final TransactionExecutor transactionExecutor;

    /** RUNNING Build만 봉인, 결과 상태가 종료 코드 */
    public RepeatStatus seal(
            StepContribution contribution,
            ChunkContext chunkContext
    ) {

        BuildRun run = run(chunkContext);
        BuildRow started = run
                .state()
                .build();

        if (started
                .status() != BuildStatus.RUNNING) {
            return RepeatStatus.FINISHED;
        }

        UUID buildId = started
                .buildId();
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
        BuildStatus status = transactionExecutor
                .write(() -> buildService
                        .result(buildId))
                .status();
        contribution
                .setExitStatus(new ExitStatus(switch (status) {
                    case SEALED -> EXIT_SEALED;
                    case RUNNING -> ParseStepItems.EXIT_RUNNING;
                    default -> ParseStepItems.EXIT_TERMINAL;
                }));

        return RepeatStatus.FINISHED;
    }

    /** SEALED면 Pack 채택 또는 작성과 게시, 이미 SUCCEEDED면 게시 객체 확인과 정리 뒤 끝 */
    public RepeatStatus packWrite(
            StepContribution contribution,
            ChunkContext chunkContext
    ) {

        BuildRun run = run(chunkContext);
        UUID buildId = run
                .state()
                .build()
                .buildId();
        ExportTarget target = transactionExecutor
                .write(() -> buildService
                        .exportTarget(buildId));
        BuildRow build = target
                .build();
        switch (build
                .status()) {
            case SUCCEEDED -> {
                packExportService
                        .verifyRecorded(build);
                packExportService
                        .prune(build);
                contribution
                        .setExitStatus(new ExitStatus(ParseStepItems.EXIT_TERMINAL));

                return RepeatStatus.FINISHED;
            }
            case SEALED -> {
            }
            default -> throw new BuildNotExportableException(
                    buildId
                            .toString(),
                    "status " + build
                            .status()
            );
        }

        if (target
                .chunkReceipt()
                .byteCount() > PackWriter.MAX_PACK_BYTES) {
            throw new BuildNotExportableException(
                    buildId
                            .toString(),
                    "CHUNK artifacts exceed the pack size limit"
            );
        }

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

        run
                .packed(
                        target,
                        pack
                );

        return RepeatStatus.FINISHED;
    }

    /** 같은 object key로 객체 저장소 게시, 이미 있으면 checksum 비교 */
    public RepeatStatus upload(
            StepContribution contribution,
            ChunkContext chunkContext
    ) {

        BuildRun run = run(chunkContext);
        UUID buildId = buildId(run);
        long uploadStarted = stageStart(
                "UPLOAD",
                buildId
        );
        packExportService
                .upload(run
                        .pack());
        stageEnd(
                "UPLOAD",
                buildId,
                uploadStarted,
                ""
        );

        return RepeatStatus.FINISHED;
    }

    /** SUCCEEDED와 발행 번호 기록, 바뀌지 않았는데 SEALED면 발행 번호 불일치 */
    public RepeatStatus markSucceeded(
            StepContribution contribution,
            ChunkContext chunkContext
    ) {

        BuildRun run = run(chunkContext);
        UUID buildId = buildId(run);
        long markStarted = stageStart(
                "MARK_SUCCEEDED",
                buildId
        );
        boolean marked = buildWork
                .markSucceeded(
                        run
                                .target(),
                        run
                                .pack(),
                        run
                                .expected()
                );
        stageEnd(
                "MARK_SUCCEEDED",
                buildId,
                markStarted,
                ""
        );
        ExportTarget succeeded = transactionExecutor
                .write(() -> buildService
                        .exportTarget(buildId));

        // 바뀌지 않았는데 SUCCEEDED면 같은 Build를 먼저 끝낸 다른 요청의 재생, SEALED면 발행 번호 불일치
        if (!marked && succeeded
                .build()
                .status() != BuildStatus.SUCCEEDED) {
            throw new PublicationConflictException(
                    buildId
                            .toString(),
                    run
                            .expected()
            );
        }

        run
                .marked(succeeded);

        return RepeatStatus.FINISHED;
    }

    /** 기록된 checksum 이름이 아닌 Pack 파일 삭제 */
    public RepeatStatus prune(
            StepContribution contribution,
            ChunkContext chunkContext
    ) {

        BuildRun run = run(chunkContext);
        UUID buildId = buildId(run);
        long pruneStarted = stageStart(
                "PRUNE",
                buildId
        );
        packExportService
                .prune(run
                        .succeeded()
                        .build());
        stageEnd(
                "PRUNE",
                buildId,
                pruneStarted,
                ""
        );

        return RepeatStatus.FINISHED;
    }

    // Job 파라미터 jobKey로 찾은 실행 문맥
    private BuildRun run(ChunkContext chunkContext) {

        return buildRunRegistry
                .get((String) chunkContext
                        .getStepContext()
                        .getJobParameters()
                        .get(BuildJobConfig.JOB_KEY));
    }

    // 실행 문맥의 Build id
    private static UUID buildId(BuildRun run) {

        return run
                .state()
                .build()
                .buildId();
    }
}
