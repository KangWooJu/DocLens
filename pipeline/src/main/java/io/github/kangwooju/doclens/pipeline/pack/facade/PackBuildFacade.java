package io.github.kangwooju.doclens.pipeline.pack.facade;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.core.embedding.exception.EmbeddingException;
import io.github.kangwooju.doclens.core.pack.dto.PackDocument;
import io.github.kangwooju.doclens.core.pack.writer.PackWriter;
import io.github.kangwooju.doclens.pipeline.chunk.service.ChunkService;
import io.github.kangwooju.doclens.pipeline.collected.dto.ObjectRef;
import io.github.kangwooju.doclens.pipeline.collected.dto.ProcessRequest;
import io.github.kangwooju.doclens.pipeline.collected.dto.ProcessingReceipt;
import io.github.kangwooju.doclens.pipeline.collected.service.CollectedRunService;
import io.github.kangwooju.doclens.pipeline.embed.dto.ChunkCoverage;
import io.github.kangwooju.doclens.pipeline.embed.dto.DocumentVectors;
import io.github.kangwooju.doclens.pipeline.embed.service.EmbedService;
import io.github.kangwooju.doclens.pipeline.global.lookup.LazyMap;
import io.github.kangwooju.doclens.pipeline.global.transaction.TransactionExecutor;
import io.github.kangwooju.doclens.pipeline.pack.dto.ArtifactRow;
import io.github.kangwooju.doclens.pipeline.pack.dto.BuildRequest;
import io.github.kangwooju.doclens.pipeline.pack.dto.BuildResult;
import io.github.kangwooju.doclens.pipeline.pack.dto.BuildRow;
import io.github.kangwooju.doclens.pipeline.pack.dto.BuildState;
import io.github.kangwooju.doclens.pipeline.pack.dto.ExportTarget;
import io.github.kangwooju.doclens.pipeline.pack.dto.LegalReport;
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
import io.github.kangwooju.doclens.pipeline.pack.service.LegalGateService;
import io.github.kangwooju.doclens.pipeline.pack.service.PackExportService;
import io.github.kangwooju.doclens.pipeline.pack.service.ProcessingConfigService;
import io.github.kangwooju.doclens.pipeline.pack.service.PublicationService;
import io.github.kangwooju.doclens.pipeline.pack.type.BuildStatus;
import io.github.kangwooju.doclens.pipeline.pack.type.SourceReadOutcome;
import io.github.kangwooju.doclens.pipeline.parse.dto.SourceDocument;
import io.github.kangwooju.doclens.pipeline.parse.dto.StructuredDocument;
import io.github.kangwooju.doclens.pipeline.parse.exception.DocumentHoldException;
import io.github.kangwooju.doclens.pipeline.parse.service.DocumentParseService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 원본에서 Pack까지의 순서와 트랜잭션 범위
 * 같은 요청을 다시 보내면 산출물이 없는 문서부터 이어 감
 * 단계마다 `stage=<이름> buildId=<id> start`와 `end ms=<n>` 로그 한 줄씩, 측정 하네스가 읽음
 * 임베딩이 켜져 있으면 PARSE_CHUNK와 SEAL 사이에 EMBED 단계
 * 발행한 Build마다 앞 발행 Build와의 원본 차이 `snapshotDiff` 로그 한 줄
 * processRequest Build는 PACK_WRITE와 UPLOAD 사이에 발행 관문 C1, 위반이 있거나 검사가 실패하면 Build를 FAILED로 끝내 업로드와 발행 번호, manifest 없음
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PackBuildFacade {

    // Build 행이 생기기 전 단계 로그의 buildId 자리
    private static final String NO_BUILD = "-";

    // 원본 차이 로그에 종류마다 남길 documentId 수
    private static final int SNAPSHOT_DIFF_IDS = 20;

    private final ProcessingConfigService processingConfigService;
    private final BuildService buildService;
    private final PackExportService packExportService;
    private final DocumentParseService documentParseService;
    private final ChunkService chunkService;
    private final TransactionExecutor transactionExecutor;
    private final CollectedRunService collectedRunService;
    private final PublicationService publicationService;
    private final EmbedService embedService;
    private final LegalGateService legalGateService;

    // readyRun마다 처리 하나, 인스턴스 하나 기준이고 항목이 readyRun마다 하나라 하루 하나씩 늘어남, 인스턴스가 둘이 되면 PostgreSQL advisory lock
    private final ConcurrentMap<String, ReentrantLock> inFlight = new ConcurrentHashMap<>();

    /**
     * contracts processRequest 하나를 요청 스레드에서 Build, Export, 발행까지 처리하고 receipt 반환
     * 같은 readyRun 요청은 한 번에 하나, 처리 중에 온 요청은 기다리지 않고 BuildPendingException, 끝난 뒤 같은 본문 재전송은 같은 Build의 receipt
     * 결과가 RUNNING, NEEDS_REVIEW, FAILED이면 결과별 예외, 발행 번호 불일치는 PublicationConflictException
     */
    public ProcessingReceipt process(String processRequestJson) {

        ProcessRequest processRequest = collectedRunService
                .processRequest(processRequestJson);
        ReentrantLock lock = inFlight
                .computeIfAbsent(
                        processRequest
                                .readyRunId(),
                        readyRunId -> new ReentrantLock()
                );

        if (!lock
                .tryLock()) {
            throw BuildPendingException
                    .inFlight(processRequest
                            .readyRunId());
        }

        try {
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
                            .expectedPublicationSequence(),
                    true
            );

            return receipt(
                    request,
                    published(result)
            );
        } finally {
            lock
                    .unlock();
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
     * 발행 관문 C1은 processRequest 처리에서만
     */
    public BuildResult build(
            BuildRequest request,
            Long expected
    ) {

        return build(
                request,
                expected,
                false
        );
    }

    // ingest 뒤 봉인됐거나 이미 성공한 Build면 export까지, legalGate면 봉인된 Build의 UPLOAD 전 발행 관문 C1
    private BuildResult build(
            BuildRequest request,
            Long expected,
            boolean legalGate
    ) {

        BuildResult ingested = ingest(request);

        if (ingested
                .status() == BuildStatus.SEALED || ingested
                        .status() == BuildStatus.SUCCEEDED) {
            return export(
                    ingested
                            .buildId(),
                    expected,
                    legalGate ? request : null
            );
        }

        return ingested;
    }

    /**
     * 봉인된 Build를 원본 없이 PostgreSQL만 읽어 Pack으로 게시
     * RUNNING은 그대로 반환, 보류, 실패, 없는 Build는 BuildNotExportableException, 성공한 Build는 게시 객체 확인과 정리 뒤 기존 결과
     */
    public BuildResult export(UUID buildId) {

        return export(
                buildId,
                null,
                null
        );
    }

    // 봉인된 Build의 Export, SUCCEEDED 기록은 expected 발행 번호 확인 뒤, legalGate가 있으면 그 요청의 원본으로 UPLOAD 전 발행 관문 C1
    private BuildResult export(
            UUID buildId,
            Long expected,
            BuildRequest legalGate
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
                        expected,
                        legalGate
                );
            }
        }

        throw new IllegalStateException("unknown status " + build
                .status());
    }

    /**
     * Build 시작 또는 재개, 산출물 없는 문서만 PARSE와 CHUNK, 모두 있으면 봉인
     * 남은 문서가 있으면 include와 xref 제목 재료인 AsciiDoc 쪽을 먼저 모두 읽고 하나라도 객체가 없으면 어떤 문서도 파싱하지 않고 RUNNING 그대로 반환
     * 산출물이 이미 있는 재개는 그 전체 읽기를 통과한 Build라 남은 문서가 찾는 입력만 읽고, 그 입력이 없으면 그 문서를 저장하지 않고 RUNNING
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
        boolean resumed = state
                .pending()
                .size() < request
                        .sources()
                        .size();
        // 재개 Build의 파싱 입력, canonicalUrl로 찾음
        Map<String, SourceEntry> entries = resumed ? byCanonicalUrl(parseInputs(request)) : Map
                .of();
        // 재개 Build에서 처음 찾을 때 읽은 결과
        LazyMap<String, SourceRead> resumeReads = resumed ? new LazyMap<>(url -> read(
                state,
                entries
                        .get(url)
        )) : null;
        // 재개 Build에서 처음 읽지 못한 입력
        AtomicReference<SourceEntry> missedInput = new AtomicReference<>();
        Map<String, SourceDocument> inputs = resumed ? new LazyMap<>(url -> input(
                resumeReads
                        .get(url),
                entries
                        .get(url),
                missedInput
        )) : new HashMap<>();
        // 파싱 전에 읽은 원본, 남은 문서 차례에 다시 읽지 않도록 documentId로 찾음
        Map<String, SourceDocument> readDocuments = new HashMap<>();

        if (!resumed && !state
                .pending()
                .isEmpty()) {
            List<SourceEntry> parseInputs = parseInputs(request);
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
            SourceRead read;

            if (document != null) {
                read = new SourceRead(
                        SourceReadOutcome.READ,
                        document
                );
            } else if (resumed && source
                    .equals(entries
                            .get(source
                                    .canonicalUrl()))) {
                read = resumeReads
                        .get(source
                                .canonicalUrl());
            } else {
                read = buildService
                        .readSource(
                                state
                                        .build(),
                                source
                        );
            }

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

            ArtifactRow artifact = artifact(
                    read,
                    inputs
            );
            SourceEntry missed = missedInput
                    .get();

            if (missed != null) {
                if (resumeReads
                        .get(missed
                                .canonicalUrl())
                        .outcome() == SourceReadOutcome.MISSING) {
                    return result(state);
                }

                return fail(
                        state,
                        missed
                );
            }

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
                " docs=" + parsed + (resumed ? " reads=" + resumeReads
                        .loaded() : "")
        );
        if (embedService
                .enabled()) {
            Optional<BuildResult> unsealed = embed(state);

            if (unsealed
                    .isPresent()) {
                return unsealed
                        .get();
            }
        }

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

    // 임베딩이 켜진 Build의 EMBED 단계, 벡터가 없는 DONE 문서만 문서 하나씩 추론(트랜잭션 밖)하고 짧은 트랜잭션 하나로 저장
    // 남은 원본이 있어 영수증을 쓰지 못하면 현재 상태(RUNNING), 추론 실패와 영수증 뒤 청크 집합 불일치는 FAILED, 봉인으로 넘어가면 빈 값
    private Optional<BuildResult> embed(BuildState state) {

        UUID buildId = state
                .build()
                .buildId();
        long started = stageStart(
                "EMBED",
                buildId
        );
        List<String> documents = transactionExecutor
                .write(() -> embedService
                        .pendingDocuments(buildId));
        int chunks = 0;
        int truncated = 0;
        int batches = 0;

        for (String documentId : documents) {
            String packDocumentJson = transactionExecutor
                    .write(() -> embedService
                            .packDocumentJson(
                                    buildId,
                                    documentId
                            ));
            DocumentVectors vectors;

            try {
                vectors = embedService
                        .embed(packDocumentJson);
            } catch (EmbeddingException exception) {
                failBuild(
                        buildId,
                        "embedding failed for " + documentId + ": " + exception
                                .getMessage()
                );

                return Optional
                        .of(result(state));
            }

            transactionExecutor
                    .write(() -> {
                        embedService
                                .save(
                                        buildId,
                                        vectors
                                );

                        return null;
                    });
            chunks += vectors
                    .vectors()
                    .size();
            truncated += vectors
                    .truncated();
            batches += vectors
                    .batches();
        }

        boolean receipted = transactionExecutor
                .write(() -> embedService
                        .ensureReceipt(buildId));
        stageEnd(
                "EMBED",
                buildId,
                started,
                " docs=" + documents
                        .size() + " chunks=" + chunks + " truncated=" + truncated + " batches=" + batches
        );

        if (!receipted) {
            return Optional
                    .of(result(state));
        }

        ChunkCoverage coverage = transactionExecutor
                .write(() -> embedService
                        .coverage(buildId));

        if (!coverage
                .complete()) {
            failBuild(
                    buildId,
                    "chunk vectors differ from DONE chunks: missing " + coverage
                            .missing() + ", extra " + coverage
                                    .extra()
            );

            return Optional
                    .of(result(state));
        }

        return Optional
                .empty();
    }

    // RUNNING Build를 사유와 함께 실패로 기록
    private void failBuild(
            UUID buildId,
            String reason
    ) {

        transactionExecutor
                .write(() -> {
                    buildService
                            .fail(
                                    buildId,
                                    reason
                            );

                    return null;
                });
    }

    // 파싱 전에 모두 읽어 두는 입력, include 전부와 AsciiDoc으로 변환하는 원본 전부
    private List<SourceEntry> parseInputs(BuildRequest request) {

        List<SourceEntry> inputs = new ArrayList<>(request
                .includes());

        for (SourceEntry source : request
                .sources()) {
            if (documentParseService
                    .convertsAsciidoc(
                            request
                                    .project(),
                            source
                                    .documentType(),
                            source
                                    .finalUrl()
                    )) {
                inputs
                        .add(source);
            }
        }

        return inputs;
    }

    // canonicalUrl로 찾는 입력, 같은 URL은 뒤 항목
    private static Map<String, SourceEntry> byCanonicalUrl(List<SourceEntry> inputs) {

        Map<String, SourceEntry> entries = new HashMap<>();

        for (SourceEntry input : inputs) {
            entries
                    .put(
                            input
                                    .canonicalUrl(),
                            input
                    );
        }

        return entries;
    }

    // 파싱 입력 하나의 읽기 결과, 목록에 없으면 빈 값
    private SourceRead read(
            BuildState state,
            SourceEntry entry
    ) {

        return entry == null ? null : buildService
                .readSource(
                        state
                                .build(),
                        entry
                );
    }

    // 파서에 줄 입력 문서, 읽지 못했으면 처음 하나를 기록하고 빈 값
    private static SourceDocument input(
            SourceRead read,
            SourceEntry entry,
            AtomicReference<SourceEntry> missedInput
    ) {

        if (read == null) {
            return null;
        }

        if (read
                .outcome() != SourceReadOutcome.READ) {
            missedInput
                    .compareAndSet(
                            null,
                            entry
                    );

            return null;
        }

        return read
                .document();
    }

    // 봉인된 Build의 Pack 채택 또는 작성, 게시, 발행 관문 C1(legalGate가 있을 때), 업로드, SUCCEEDED 기록, 정리
    private BuildResult exportSealed(
            ExportTarget target,
            Long expected,
            BuildRequest legalGate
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

        if (legalGate != null && !passesLegalGate(
                legalGate,
                build,
                pack
        )) {
            return result(buildId);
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
        boolean marked = markSucceeded(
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

        if (marked) {
            logSnapshotDiff(buildId);
        }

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

    // 이번에 발행한 Build의 원본 차이 로그 한 줄, 문서 제거가 registry 목록 수정으로만 생겨 보이게 함
    private void logSnapshotDiff(UUID buildId) {

        log
                .info(
                        "snapshotDiff buildId={} {}",
                        buildId,
                        transactionExecutor
                                .readSnapshot(() -> buildService
                                        .snapshotDiff(buildId))
                                .summary(SNAPSHOT_DIFF_IDS)
                );
    }

    // SUCCEEDED 기록, expected가 null이면 같은 번호를 먼저 받은 다른 Build와의 경합으로 보고 한 번 다시
    private boolean markSucceeded(
            ExportTarget target,
            PackRecord pack,
            Long expected
    ) {

        try {
            return markSucceededOnce(
                    target,
                    pack,
                    expected
            );
        } catch (DuplicateKeyException exception) {
            if (expected != null) {
                throw new PublicationConflictException(
                        target
                                .build()
                                .buildId()
                                .toString(),
                        expected
                );
            }

            return markSucceededOnce(
                    target,
                    pack,
                    null
            );
        }
    }

    // SUCCEEDED 기록 트랜잭션 하나, 바뀌었으면 true
    private boolean markSucceededOnce(
            ExportTarget target,
            PackRecord pack,
            Long expected
    ) {

        return transactionExecutor
                .write(() -> buildService
                        .markSucceeded(
                                target
                                        .build()
                                        .buildId(),
                                pack,
                                target
                                        .chunkReceipt()
                                        .itemCount(),
                                expected
                        ));
    }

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
            case RUNNING -> throw BuildPendingException
                    .running(buildId);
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

    // 발행한 Build의 manifest 게시와 receipt, 활성화 작업은 아직 없어 null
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

    // 발행 관문 C1, UPLOAD 전 문서와 include 원본을 다시 읽어 로컬 Pack 검사, 위반이 있거나 검사가 실패하면 Build를 FAILED로 끝내고 false
    private boolean passesLegalGate(
            BuildRequest request,
            BuildRow build,
            PackRecord pack
    ) {

        UUID buildId = build
                .buildId();
        long started = stageStart(
                "LEGAL_GATE",
                buildId
        );
        String reason;

        try {
            List<SourceEntry> entries = new ArrayList<>(request
                    .sources());
            entries
                    .addAll(request
                            .includes());
            LegalReport report = legalGateService
                    .check(
                            request,
                            build,
                            pack,
                            buildService
                                    .readSources(
                                            build,
                                            entries
                                    )
                    );
            List<String> violations = report
                    .violations();
            stageEnd(
                    "LEGAL_GATE",
                    buildId,
                    started,
                    " violations=" + violations
                            .size()
            );

            if (violations
                    .isEmpty()) {
                return true;
            }

            reason = "legal gate C1 found " + violations
                    .size() + " violations, first: " + violations
                            .getFirst() + ", report " + report
                                    .objectKey();
        } catch (RuntimeException exception) {
            log
                    .warn(
                            "legalGate buildId={} check failed: {}",
                            buildId,
                            exception
                                    .toString()
                    );
            stageEnd(
                    "LEGAL_GATE",
                    buildId,
                    started,
                    " failed=true"
            );
            reason = "legal gate C1 check failed: " + exception;
        }

        String failureReason = reason;
        transactionExecutor
                .write(() -> buildService
                        .failSealed(
                                buildId,
                                failureReason
                        ));
        log
                .warn(
                        "legalGate buildId={} blocked: {}",
                        buildId,
                        failureReason
                );

        return false;
    }

    // 원본 bytes가 rawSha256과 달라 Build 실패 기록 뒤 현재 상태
    private BuildResult fail(
            BuildState state,
            SourceEntry source
    ) {

        transactionExecutor
                .write(() -> {
                    buildService
                            .fail(
                                    state
                                            .build()
                                            .buildId(),
                                    "raw bytes do not match rawSha256 for " + source
                                            .documentId()
                            );

                    return null;
                });

        return result(state);
    }

    // 원본 하나의 PARSE와 CHUNK 산출물, 보류면 보류 행, CPU 작업이라 트랜잭션 밖
    private ArtifactRow artifact(
            SourceRead read,
            Map<String, SourceDocument> inputs
    ) {

        try {
            StructuredDocument structured = documentParseService
                    .parse(
                            read
                                    .document(),
                            inputs
                    );
            PackDocument packDocument = chunkService
                    .chunk(structured);

            return buildService
                    .prepareArtifact(
                            read
                                    .document(),
                            structured,
                            packDocument,
                            inputs
                    );
        } catch (DocumentHoldException exception) {
            return buildService
                    .prepareHeld(exception
                            .reason());
        }
    }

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

    // 단계 시작 로그 뒤 시작 시각(ns)
    private static long stageStart(
            String stage,
            Object buildId
    ) {

        log
                .info(
                        "stage={} buildId={} start",
                        stage,
                        buildId
                );

        return System
                .nanoTime();
    }

    // 단계 끝 로그, 걸린 ms와 덧붙일 값(앞에 공백 포함, 없으면 빈 문자열)
    private static void stageEnd(
            String stage,
            Object buildId,
            long started,
            String detail
    ) {

        log
                .info(
                        "stage={} buildId={} end ms={}{}",
                        stage,
                        buildId,
                        (System
                                .nanoTime() - started) / 1_000_000,
                        detail
                );
    }
}
