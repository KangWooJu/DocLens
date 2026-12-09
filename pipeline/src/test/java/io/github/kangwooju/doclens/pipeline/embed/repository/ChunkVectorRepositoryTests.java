package io.github.kangwooju.doclens.pipeline.embed.repository;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import io.github.kangwooju.doclens.pipeline.embed.dto.ChunkVector;
import io.github.kangwooju.doclens.testsupport.PostgresTestConfiguration;

@SpringBootTest
@Import(PostgresTestConfiguration.class)
@DisplayName("청크 벡터 저장과 정확 검색")
class ChunkVectorRepositoryTests {

    private static final int DIMENSION = 384;

    private static final String HASH = "sha256:" + "a"
            .repeat(64);

    @Autowired
    private ChunkVectorRepository chunkVectorRepository;

    @Autowired
    private JdbcClient jdbcClient;

    // 시험마다 pipeline 표 비우기
    @BeforeEach
    void clean() {

        jdbcClient
                .sql("TRUNCATE pipeline.builds CASCADE")
                .update();
    }

    @Test
    @DisplayName("저장한 float32 값은 읽을 때 비트 그대로, chunkId 순")
    void keepsFloatBitsInChunkIdOrder() {

        UUID buildId = insertDoneDocuments(List
                .of(id('d')));
        float[] exact = new float[DIMENSION];
        exact[0] = Float.MIN_VALUE;
        exact[1] = -0.0f;
        exact[2] = 1.0f / 3.0f;
        exact[3] = Float.MAX_VALUE;
        exact[4] = 0.1f;
        float[] random = randomUnit(new Random(7));

        chunkVectorRepository
                .insert(
                        buildId,
                        List
                                .of(
                                        new ChunkVector(
                                                id('2'),
                                                id('d'),
                                                600,
                                                random
                                        ),
                                        new ChunkVector(
                                                id('1'),
                                                id('d'),
                                                3,
                                                exact
                                        )
                                )
                );

        List<ChunkVector> read = new ArrayList<>();
        chunkVectorRepository
                .stream(
                        buildId,
                        read::add
                );

        assertEquals(
                List
                        .of(
                                id('1'),
                                id('2')
                        ),
                read
                        .stream()
                        .map(ChunkVector::chunkId)
                        .toList()
        );
        assertEquals(
                3,
                read
                        .getFirst()
                        .tokenCount()
        );
        assertArrayEquals(
                bits(exact),
                bits(read
                        .getFirst()
                        .vector())
        );
        assertArrayEquals(
                bits(random),
                bits(read
                        .get(1)
                        .vector())
        );
    }

    @Test
    @DisplayName("PG 내적 정확 검색 순서는 Java 전수 비교 순서와 같고 같은 점수는 chunkId 순")
    void exactSearchMatchesBruteForce() {

        Random random = new Random(42);
        UUID buildId = insertDoneDocuments(List
                .of(
                        id('d'),
                        id('e')
                ));
        List<ChunkVector> vectors = new ArrayList<>();

        for (int index = 0; index < 40; index++) {
            vectors
                    .add(new ChunkVector(
                            "sha256:%064x"
                                    .formatted(index * 7919L + 13),
                            index % 2 == 0 ? id('d') : id('e'),
                            10,
                            randomUnit(random)
                    ));
        }

        float[] query = randomUnit(random);
        // 질의와 같은 벡터 두 개, 점수가 같아 chunkId 순으로만 갈림
        vectors
                .add(new ChunkVector(
                        id('f'),
                        id('e'),
                        10,
                        query
                ));
        vectors
                .add(new ChunkVector(
                        id('c'),
                        id('d'),
                        10,
                        query
                ));
        chunkVectorRepository
                .insert(
                        buildId,
                        vectors
                );

        List<ChunkVector> expected = vectors
                .stream()
                .sorted(Comparator
                        .comparingDouble((ChunkVector vector) -> -dot(
                                vector
                                        .vector(),
                                query
                        ))
                        .thenComparing(ChunkVector::chunkId))
                .toList();

        for (int index = 2; index + 1 < expected
                .size(); index++) {
            assertTrue(dot(
                    expected
                            .get(index)
                            .vector(),
                    query
            ) - dot(
                    expected
                            .get(index + 1)
                            .vector(),
                    query
            ) > 1e-5);
        }

        assertEquals(
                expected
                        .stream()
                        .limit(20)
                        .map(ChunkVector::chunkId)
                        .toList(),
                chunkVectorRepository
                        .nearest(
                                buildId,
                                query,
                                20
                        )
        );
        assertEquals(
                List
                        .of(
                                id('c'),
                                id('f')
                        ),
                expected
                        .stream()
                        .limit(2)
                        .map(ChunkVector::chunkId)
                        .toList()
        );
    }

    // 한 글자를 64번 반복한 sha256 id
    private static String id(char digit) {

        return "sha256:" + String
                .valueOf(digit)
                .repeat(64);
    }

    // DONE 산출물이 있는 Build 하나
    private UUID insertDoneDocuments(List<String> documentIds) {

        UUID buildId = UUID
                .randomUUID();
        jdbcClient
                .sql("""
                        INSERT INTO pipeline.builds (
                            build_id, job_key, pack_id, source_attribution, created_by, project, exact_version,
                            applicability, run_input_snapshot_hash, input_scope_key, input_snapshot_hash,
                            processing_config_hash, processing_config_json, parser_policy_version,
                            chunker_policy_version, source_digest, document_count, status)
                        VALUES (
                            :buildId, :hash, 'spring-boot-4.1.2', 'Spring documentation, Apache-2.0', 'doclens-pipeline',
                            'spring-boot', '4.1.2', 'EXACT_RELEASE', :hash, :hash, :hash,
                            'sha256:' || encode(sha256(convert_to('{}', 'UTF8')), 'hex'), '{}',
                            'parser-v3', 'chunker-v2-jdk21', :hash, :count, 'RUNNING')
                        """)
                .param(
                        "buildId",
                        buildId
                )
                .param(
                        "hash",
                        HASH
                )
                .param(
                        "count",
                        documentIds
                                .size()
                )
                .update();

        for (String documentId : documentIds) {
            jdbcClient
                    .sql("INSERT INTO pipeline.build_sources VALUES (?, ?, 'REFERENCE', ?, ?, ?, 'snap-1', ?, 'raw/a.html')")
                    .params(
                            buildId,
                            documentId,
                            "https://docs.spring.io/" + documentId,
                            "https://docs.spring.io/" + documentId,
                            "https://docs.spring.io/" + documentId,
                            HASH
                    )
                    .update();
            jdbcClient
                    .sql("""
                            INSERT INTO pipeline.document_artifacts (
                                build_id, document_id, outcome, structured_json, structured_sha256,
                                pack_document_json, pack_document_sha256)
                            VALUES (?, ?, 'DONE', '{}', 'sha256:' || encode(sha256(convert_to('{}', 'UTF8')), 'hex'),
                                '{}', 'sha256:' || encode(sha256(convert_to('{}', 'UTF8')), 'hex'))
                            """)
                    .params(
                            buildId,
                            documentId
                    )
                    .update();
        }

        return buildId;
    }

    // L2 정규화한 무작위 float32 벡터
    private static float[] randomUnit(Random random) {

        float[] vector = new float[DIMENSION];
        double norm = 0;

        for (int index = 0; index < DIMENSION; index++) {
            vector[index] = (float) random
                    .nextGaussian();
            norm += vector[index] * vector[index];
        }

        for (int index = 0; index < DIMENSION; index++) {
            vector[index] = (float) (vector[index] / Math
                    .sqrt(norm));
        }

        return vector;
    }

    // 두 벡터의 내적
    private static double dot(
            float[] left,
            float[] right
    ) {

        double sum = 0;

        for (int index = 0; index < left.length; index++) {
            sum += (double) left[index] * right[index];
        }

        return sum;
    }

    // float 배열의 비트 표현
    private static int[] bits(float[] values) {

        int[] bits = new int[values.length];

        for (int index = 0; index < values.length; index++) {
            bits[index] = Float
                    .floatToRawIntBits(values[index]);
        }

        return bits;
    }
}
