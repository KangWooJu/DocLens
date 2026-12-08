package io.github.kangwooju.doclens.pipeline.pack.batch;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.core.pack.dto.PackDocument;
import io.github.kangwooju.doclens.pipeline.chunk.service.ChunkService;
import io.github.kangwooju.doclens.pipeline.global.transaction.TransactionExecutor;
import io.github.kangwooju.doclens.pipeline.pack.dto.ArtifactRow;
import io.github.kangwooju.doclens.pipeline.pack.dto.BuildRequest;
import io.github.kangwooju.doclens.pipeline.pack.dto.ExportTarget;
import io.github.kangwooju.doclens.pipeline.pack.dto.PackRecord;
import io.github.kangwooju.doclens.pipeline.pack.dto.SourceEntry;
import io.github.kangwooju.doclens.pipeline.pack.dto.SourceRead;
import io.github.kangwooju.doclens.pipeline.pack.exception.PublicationConflictException;
import io.github.kangwooju.doclens.pipeline.pack.service.BuildService;
import io.github.kangwooju.doclens.pipeline.parse.dto.SourceDocument;
import io.github.kangwooju.doclens.pipeline.parse.dto.StructuredDocument;
import io.github.kangwooju.doclens.pipeline.parse.exception.DocumentHoldException;
import io.github.kangwooju.doclens.pipeline.parse.service.DocumentParseService;
import lombok.RequiredArgsConstructor;

/**
 * Facade의 ingest, export와 Job Step이 함께 쓰는 Build 작업 한 벌
 * 파싱 입력 선택, 문서 하나의 산출물, 원본 불일치 실패 기록, SUCCEEDED 기록
 */
@Component
@RequiredArgsConstructor
public class BuildWork {

    private final BuildService buildService;
    private final DocumentParseService documentParseService;
    private final ChunkService chunkService;
    private final TransactionExecutor transactionExecutor;

    /** 파싱 전에 모두 읽어 두는 입력, include 전부와 AsciiDoc으로 변환하는 원본 전부 */
    public List<SourceEntry> parseInputs(BuildRequest request) {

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

    /** 원본 하나의 PARSE와 CHUNK 산출물, 보류면 보류 행, CPU 작업이라 트랜잭션을 열지 않음 */
    public ArtifactRow artifact(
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
                            structured,
                            packDocument
                    );
        } catch (DocumentHoldException exception) {
            return buildService
                    .prepareHeld(exception
                            .reason());
        }
    }

    /** 원본 bytes가 rawSha256과 달라 Build 실패 기록, 호출한 쪽 트랜잭션 안 */
    public void fail(
            UUID buildId,
            SourceEntry source
    ) {

        buildService
                .fail(
                        buildId,
                        "raw bytes do not match rawSha256 for " + source
                                .documentId()
                );
    }

    /** SUCCEEDED 기록, 바뀌었으면 true, expected가 null이면 같은 번호를 먼저 받은 다른 Build와의 경합으로 보고 한 번 다시 */
    public boolean markSucceeded(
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
}
