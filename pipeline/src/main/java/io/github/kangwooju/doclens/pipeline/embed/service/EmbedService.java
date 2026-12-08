package io.github.kangwooju.doclens.pipeline.embed.service;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import io.github.kangwooju.doclens.core.embedding.TextEmbedder;
import io.github.kangwooju.doclens.core.embedding.dto.Embedding;
import io.github.kangwooju.doclens.core.embedding.type.EmbeddingRole;
import io.github.kangwooju.doclens.core.pack.dto.PackChunk;
import io.github.kangwooju.doclens.core.pack.dto.PackDocument;
import io.github.kangwooju.doclens.pipeline.embed.dto.ChunkCoverage;
import io.github.kangwooju.doclens.pipeline.embed.dto.ChunkVector;
import io.github.kangwooju.doclens.pipeline.embed.dto.DocumentVectors;
import io.github.kangwooju.doclens.pipeline.embed.repository.ChunkVectorRepository;
import io.github.kangwooju.doclens.pipeline.pack.converter.PackDocumentConverter;
import io.github.kangwooju.doclens.pipeline.pack.dto.StageDigest;
import io.github.kangwooju.doclens.pipeline.pack.helper.BuildDigestHelper;
import io.github.kangwooju.doclens.pipeline.pack.repository.BuildRepository;
import lombok.RequiredArgsConstructor;

/**
 * EMBED 단계, DONE 문서의 청크를 문서 안 ordinal 순 묶음으로 임베딩해 문서 단위로 저장
 * 트랜잭션 범위는 Facade가 정하고 추론은 트랜잭션 밖에서만
 */
@Service
@RequiredArgsConstructor
public class EmbedService {

    /** 영수증 단계 이름 */
    public static final String STAGE = "EMBED";

    // passage 입력의 제목 경로와 본문 사이
    private static final String HEADING_SEPARATOR = "\n\n";

    private final ChunkVectorRepository chunkVectorRepository;
    private final BuildRepository buildRepository;
    private final BuildDigestHelper buildDigestHelper;
    private final PackDocumentConverter packDocumentConverter;

    // 임베딩이 켜졌을 때만 있는 모델
    private final Optional<TextEmbedder> textEmbedder;

    // 문서 안 추론 묶음 크기, Lombok 생성자 매개변수로 @Value 복사
    @Value("${doclens.pipeline.embedding.batch-size}")
    private final int batchSize;

    /** 임베딩이 켜졌는지 여부 */
    public boolean enabled() {

        return textEmbedder
                .isPresent();
    }

    /** 벡터가 하나도 없는 DONE 문서, documentId 순 */
    public List<String> pendingDocuments(UUID buildId) {

        return chunkVectorRepository
                .pendingDocumentIds(buildId);
    }

    /** DONE 문서 하나의 CHUNK JSON */
    public String packDocumentJson(
            UUID buildId,
            String documentId
    ) {

        return chunkVectorRepository
                .packDocumentJson(
                        buildId,
                        documentId
                );
    }

    /** 문서 하나의 청크를 문서 순서대로 batchSize개씩 passage 임베딩, 실패는 EmbeddingException */
    public DocumentVectors embed(String packDocumentJson) {

        TextEmbedder embedder = textEmbedder
                .orElseThrow();
        PackDocument document = packDocumentConverter
                .fromJson(packDocumentJson);
        List<PackChunk> chunks = document
                .sections()
                .stream()
                .flatMap(section -> section
                        .chunks()
                        .stream())
                .toList();
        List<ChunkVector> vectors = new ArrayList<>();
        int batches = 0;
        int truncated = 0;

        for (int start = 0; start < chunks
                .size(); start += batchSize) {
            List<PackChunk> batch = chunks
                    .subList(
                            start,
                            Math
                                    .min(
                                            start + batchSize,
                                            chunks
                                                    .size()
                                    )
                    );
            List<Embedding> embeddings = embedder
                    .embed(
                            batch
                                    .stream()
                                    .map(chunk -> chunk
                                            .headingPath() + HEADING_SEPARATOR + chunk
                                                    .content())
                                    .toList(),
                            EmbeddingRole.PASSAGE
                    );

            for (int index = 0; index < batch
                    .size(); index++) {
                Embedding embedding = embeddings
                        .get(index);

                if (embedding
                        .tokenCount() > embedder
                                .contract()
                                .maxTokens()) {
                    truncated++;
                }

                vectors
                        .add(new ChunkVector(
                                batch
                                        .get(index)
                                        .chunkId(),
                                document
                                        .documentId(),
                                embedding
                                        .tokenCount(),
                                embedding
                                        .vector()
                        ));
            }

            batches++;
        }

        return new DocumentVectors(
                vectors,
                batches,
                truncated
        );
    }

    /** 문서 하나의 벡터 전부, 호출자의 트랜잭션 하나 안에서 */
    public void save(
            UUID buildId,
            DocumentVectors vectors
    ) {

        chunkVectorRepository
                .insert(
                        buildId,
                        vectors
                                .vectors()
                );
    }

    /** EMBED 영수증이 없고 산출물 없는 원본도 없으면 벡터 digest로 기록, 기록 뒤 영수증이 있으면 true */
    public boolean ensureReceipt(UUID buildId) {

        if (buildRepository
                .receipt(
                        buildId,
                        STAGE
                )
                .isPresent()) {
            return true;
        }

        if (!buildRepository
                .pendingSources(buildId)
                .isEmpty()) {
            return false;
        }

        buildRepository
                .insertReceipt(
                        buildId,
                        STAGE,
                        digest(buildId)
                );

        return true;
    }

    /** chunkId 순 [chunkId, 토큰 수, float32 little-endian bytes sha256] 목록의 digest, 벡터 수, 벡터 bytes 합 */
    public StageDigest digest(UUID buildId) {

        List<List<String>> rows = new ArrayList<>();
        long[] bytes = {0};

        chunkVectorRepository
                .stream(
                        buildId,
                        vector -> {
                            rows
                                    .add(List
                                            .of(
                                                    vector
                                                            .chunkId(),
                                                    String
                                                            .valueOf(vector
                                                                    .tokenCount()),
                                                    sha256(vector
                                                            .vector())
                                            ));
                            bytes[0] += (long) vector
                                    .vector().length * Float.BYTES;
                        }
                );

        return new StageDigest(
                buildDigestHelper
                        .stageDigest(rows),
                rows
                        .size(),
                bytes[0]
        );
    }

    /** DONE 문서 청크 id 집합과 벡터 chunk_id 집합 비교 */
    public ChunkCoverage coverage(UUID buildId) {

        Set<String> chunks = new HashSet<>(chunkVectorRepository
                .doneChunkIds(buildId));
        Set<String> vectors = new HashSet<>(chunkVectorRepository
                .chunkIds(buildId));
        int missing = (int) chunks
                .stream()
                .filter(chunkId -> !vectors
                        .contains(chunkId))
                .count();
        int extra = (int) vectors
                .stream()
                .filter(chunkId -> !chunks
                        .contains(chunkId))
                .count();

        return new ChunkCoverage(
                missing,
                extra
        );
    }

    // float32 little-endian bytes의 sha256: 접두 hex
    private static String sha256(float[] vector) {

        ByteBuffer buffer = ByteBuffer
                .allocate(vector.length * Float.BYTES)
                .order(ByteOrder.LITTLE_ENDIAN);
        buffer
                .asFloatBuffer()
                .put(vector);

        try {
            return "sha256:" + HexFormat
                    .of()
                    .formatHex(MessageDigest
                            .getInstance("SHA-256")
                            .digest(buffer
                                    .array()));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
