package io.github.kangwooju.doclens.pipeline.pack.batch;

import static io.github.kangwooju.doclens.pipeline.pack.helper.StageLogHelper.stageEnd;
import static io.github.kangwooju.doclens.pipeline.pack.helper.StageLogHelper.stageStart;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.ExitStatus;
import org.springframework.batch.core.listener.StepExecutionListener;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.item.ItemProcessor;
import org.springframework.batch.infrastructure.item.ItemStreamReader;
import org.springframework.batch.infrastructure.item.ItemWriter;

import io.github.kangwooju.doclens.pipeline.global.transaction.TransactionExecutor;
import io.github.kangwooju.doclens.pipeline.pack.batch.BuildRunRegistry.BuildRun;
import io.github.kangwooju.doclens.pipeline.pack.dto.BuildState;
import io.github.kangwooju.doclens.pipeline.pack.dto.ParsedArtifact;
import io.github.kangwooju.doclens.pipeline.pack.dto.SourceEntry;
import io.github.kangwooju.doclens.pipeline.pack.dto.SourceRead;
import io.github.kangwooju.doclens.pipeline.pack.service.BuildService;
import io.github.kangwooju.doclens.pipeline.pack.type.BuildStatus;
import io.github.kangwooju.doclens.pipeline.pack.type.SourceReadOutcome;
import io.github.kangwooju.doclens.pipeline.parse.dto.SourceDocument;

/**
 * parseStep의 reader, processor, writer, listener, Step 실행 하나마다 새 인스턴스(@StepScope)
 * A의 ingest READ_SOURCES부터 PARSE_CHUNK 끝까지와 같은 판정과 단계 로그
 * reader 상태는 저장하지 않음, 남은 문서는 매 실행 START 결과에서 다시 정해짐
 */
public class ParseStepItems implements
        ItemStreamReader<SourceEntry>,
        ItemProcessor<SourceEntry, ParsedArtifact>,
        ItemWriter<ParsedArtifact>,
        StepExecutionListener {

    /** 미리 읽기에서 원본이 없어 Build가 RUNNING으로 남음, 봉인하지 않고 Job 실패 */
    public static final String EXIT_RUNNING = "RUNNING";

    /** Build가 종단 상태(FAILED, NEEDS_REVIEW)라 Job 끝 */
    public static final String EXIT_TERMINAL = "TERMINAL";

    private final BuildRun run;
    private final BuildService buildService;
    private final BuildWork buildWork;
    private final TransactionExecutor transactionExecutor;

    private final Map<String, SourceDocument> inputs = new HashMap<>();
    // 파싱 전에 읽은 원본, 남은 문서 차례에 다시 읽지 않도록 documentId로 찾음
    private final Map<String, SourceDocument> readDocuments = new HashMap<>();
    private Iterator<SourceEntry> pending = List
            .<SourceEntry>of()
            .iterator();
    private String exitCode;
    private long parseStarted = -1;

    public ParseStepItems(
            BuildRun run,
            BuildService buildService,
            BuildWork buildWork,
            TransactionExecutor transactionExecutor
    ) {

        this.run = run;
        this.buildService = buildService;
        this.buildWork = buildWork;
        this.transactionExecutor = transactionExecutor;
    }

    @Override
    public void open(ExecutionContext executionContext) {

        BuildState state = run
                .state();

        if (state
                .build()
                .status() != BuildStatus.RUNNING) {
            return;
        }

        UUID buildId = buildId();

        if (!state
                .pending()
                .isEmpty()) {
            List<SourceEntry> parseInputs = buildWork
                    .parseInputs(run
                            .request());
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
                    exitCode = EXIT_RUNNING;

                    return;
                }

                if (read
                        .outcome() == SourceReadOutcome.HASH_MISMATCH) {
                    transactionExecutor
                            .write(() -> {
                                buildWork
                                        .fail(
                                                buildId,
                                                input
                                        );

                                return null;
                            });
                    exitCode = EXIT_TERMINAL;

                    return;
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

        parseStarted = stageStart(
                "PARSE_CHUNK",
                buildId
        );
        pending = state
                .pending()
                .iterator();
    }

    @Override
    public SourceEntry read() {

        if (exitCode != null || !pending
                .hasNext()) {
            return null;
        }

        return pending
                .next();
    }

    /** 원본 하나의 산출물, 객체가 없으면 건너뜀(null), hash 불일치면 Build 실패 기록(chunk 트랜잭션 안) 뒤 끝 */
    @Override
    public ParsedArtifact process(SourceEntry source) {

        SourceDocument document = readDocuments
                .get(source
                        .documentId());
        SourceRead read = document != null ? new SourceRead(
                SourceReadOutcome.READ,
                document
        ) : buildService
                .readSource(
                        run
                                .state()
                                .build(),
                        source
                );

        if (read
                .outcome() == SourceReadOutcome.MISSING) {
            return null;
        }

        if (read
                .outcome() == SourceReadOutcome.HASH_MISMATCH) {
            buildWork
                    .fail(
                            buildId(),
                            source
                    );
            exitCode = EXIT_TERMINAL;

            return null;
        }

        return new ParsedArtifact(
                source
                        .documentId(),
                buildWork
                        .artifact(
                                read,
                                inputs
                        )
        );
    }

    /** 문서 산출물 저장, chunk 트랜잭션에 참여 */
    @Override
    public void write(Chunk<? extends ParsedArtifact> chunk) {

        for (ParsedArtifact parsed : chunk) {
            buildService
                    .saveArtifact(
                            buildId(),
                            parsed
                                    .documentId(),
                            parsed
                                    .artifact()
                    );
        }
    }

    /** 성공한 Step만 종료 코드와 PARSE_CHUNK 끝 로그, 실패한 Step은 null(사용자 코드가 FAILED를 가리지 않도록) */
    @Override
    public ExitStatus afterStep(StepExecution stepExecution) {

        if (stepExecution
                .getStatus() != BatchStatus.COMPLETED) {
            return null;
        }

        if (exitCode != null) {
            return new ExitStatus(exitCode);
        }

        if (parseStarted >= 0) {
            stageEnd(
                    "PARSE_CHUNK",
                    buildId(),
                    parseStarted,
                    " docs=" + stepExecution
                            .getWriteCount()
            );
        }

        return null;
    }

    @Override
    public void close() {

        inputs
                .clear();
        readDocuments
                .clear();
    }

    // 이 실행의 Build id
    private UUID buildId() {

        return run
                .state()
                .build()
                .buildId();
    }
}
