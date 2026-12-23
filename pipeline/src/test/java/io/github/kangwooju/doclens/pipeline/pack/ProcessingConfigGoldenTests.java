package io.github.kangwooju.doclens.pipeline.pack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.kangwooju.doclens.core.embedding.TextEmbedder;
import io.github.kangwooju.doclens.core.embedding.dto.Embedding;
import io.github.kangwooju.doclens.core.embedding.dto.EmbeddingContract;
import io.github.kangwooju.doclens.core.embedding.fixture.FakeTextEmbedder;
import io.github.kangwooju.doclens.core.embedding.type.EmbeddingRole;
import io.github.kangwooju.doclens.core.json.CanonicalJson;
import io.github.kangwooju.doclens.embedding.onnx.EmbeddingContracts;
import io.github.kangwooju.doclens.pipeline.chunk.service.ChunkService;
import io.github.kangwooju.doclens.pipeline.pack.converter.PackDocumentConverter;
import io.github.kangwooju.doclens.pipeline.pack.dto.ProcessingConfig;
import io.github.kangwooju.doclens.pipeline.pack.policy.ProcessingConfigPolicy;
import io.github.kangwooju.doclens.pipeline.pack.service.ProcessingConfigService;
import io.github.kangwooju.doclens.pipeline.pack.store.LegalCopyStore;
import io.github.kangwooju.doclens.pipeline.parse.converter.StructuredDocumentConverter;
import io.github.kangwooju.doclens.pipeline.parse.service.DocumentParseService;
import io.github.kangwooju.doclens.pipeline.parse.store.ParserProfileStore;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 처리 설정 hash가 같으면 fixture 출력도 같음
 * 동작을 바꾸면 정책 버전을 올리고 골든 파일에 줄을 더함, 기존 줄은 CI가 지우지 못하게 막음
 */
@DisplayName("처리 설정별 골든 출력")
class ProcessingConfigGoldenTests {

    private static final String GOLDEN = "pipeline/src/test/resources/golden/processing-outputs.jsonl";

    // 현재 정책 버전, 배포 임베딩 계약, 묶음 16의 처리 설정 hash, Phase 6에서는 PR1(3.5.16, 4.0.9 프로필과 고정본)과 3.x 프로필 ENABLED, Phase 10에서는 4.0.10, 4.1.3, 4.2.0 고정본과 Framework 프로필, 그 ENABLED, Framework 고정본, 3.5.14, 3.5.15, 4.0.11, 4.1.4, 4.2.1 고정본, Framework 5.x CANDIDATE 프로필과 documentPath 값, 5.3.39 고정본, 5.x 프로필 ENABLED, Boot 2.x CANDIDATE 프로필, 2.7.18 고정본, 2.x 프로필 ENABLED, Framework 7.0.12, 7.1.1 고정본이 바꿈
    private static final String ENABLED_HASH = "sha256:820553ee1d927929d9e598bf1942be8c29a82ee684d8014d6e824e52757041cd";

    // 현재 정책 버전, 임베딩 꺼짐, 묶음 16의 처리 설정 hash, AWS scheduler.env 재승인 값
    private static final String DISABLED_HASH = "sha256:a33a2f666ce1a034c0027042bf6d321448803a4fb0fa3f6c652f810edf683b88";

    private static final JsonMapper JSON = JsonMapper
            .builder()
            .build();

    @Test
    @DisplayName("현재 처리 설정 hash의 fixture 출력 sha가 골든 줄과 같음")
    void matchesGoldenOutputs() {

        String hash = BuildFixtures
                .currentHash();
        Map<String, Map<String, String>> golden = golden(hash);

        for (String fixture : BuildFixtures.FIXTURES) {
            Map<String, String> actual = line(
                    hash,
                    fixture
            );
            Map<String, String> expected = golden
                    .get(fixture);

            assertNotNull(
                    expected,
                    "no golden line for this configuration and fixture, add to " + GOLDEN + ": " + CanonicalJson
                            .write(new HashMap<String, Object>(actual))
            );
            assertEquals(
                    expected,
                    actual,
                    "output changed without a processing configuration change: bump the parser or chunker policy version, then add the new line to " + GOLDEN
            );
        }
    }

    @Test
    @DisplayName("임베딩 켜짐과 꺼짐 처리 설정 hash는 기대 값으로 고정, 둘이 다르고 가짜 계약 modelKey는 실제와 다름")
    void pinsEmbeddingConfigHash() {

        EmbeddingContract contract = EmbeddingContracts
                .multilingualE5Small();
        ProcessingConfig enabled = new ProcessingConfigService(
                new ParserProfileStore(),
                new LegalCopyStore(),
                new ProcessingConfigPolicy(),
                Optional
                        .of(new ContractOnlyEmbedder(contract)),
                16
        )
                .current(
                        DocumentParseService.PARSER_POLICY_VERSION,
                        ChunkService.CHUNKER_POLICY_VERSION
                );

        assertEquals(
                ENABLED_HASH,
                enabled
                        .hash()
        );
        assertEquals(
                DISABLED_HASH,
                BuildFixtures
                        .currentHash()
        );
        assertNotEquals(
                BuildFixtures
                        .currentHash(),
                enabled
                        .hash()
        );
        assertTrue(enabled
                .preimageJson()
                .contains("\"modelKey\":\"" + contract
                        .modelKey() + "\""));
        assertNotEquals(
                contract
                        .modelKey(),
                FakeTextEmbedder.CONTRACT
                        .modelKey()
        );
    }

    // fixture 하나의 현재 출력 줄
    private static Map<String, String> line(
            String hash,
            String fixture
    ) {

        String structured = new StructuredDocumentConverter()
                .toJson(BuildFixtures
                        .structured(fixture));
        String packDocument = new PackDocumentConverter()
                .toJson(BuildFixtures
                        .packDocument(fixture));

        return Map
                .of(
                        "processingConfigHash",
                        hash,
                        "fixture",
                        fixture,
                        "structuredSha256",
                        CanonicalJson
                                .sha256(structured),
                        "packDocumentSha256",
                        CanonicalJson
                                .sha256(packDocument)
                );
    }

    // 골든 파일에서 hash가 같은 줄을 fixture 이름으로
    private static Map<String, Map<String, String>> golden(String hash) {

        Map<String, Map<String, String>> byFixture = new HashMap<>();

        for (String text : lines()) {
            if (text
                    .isBlank()) {
                continue;
            }

            Map<String, String> entry = JSON
                    .readValue(
                            text,
                            new TypeReference<Map<String, String>>() {
                            }
                    );

            if (hash
                    .equals(entry
                            .get("processingConfigHash"))) {
                byFixture
                        .put(
                                entry
                                        .get("fixture"),
                                entry
                        );
            }
        }

        return byFixture;
    }

    // 골든 파일 줄 목록
    private static List<String> lines() {

        try (InputStream input = ProcessingConfigGoldenTests.class
                .getResourceAsStream("/golden/processing-outputs.jsonl")) {
            if (input == null) {
                throw new IllegalStateException("missing " + GOLDEN);
            }

            return new String(
                    input
                            .readAllBytes(),
                    StandardCharsets.UTF_8
            )
                    .lines()
                    .toList();
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    // 계약만 돌려주는 임베딩, 처리 설정 hash 계산에는 모델 파일이 필요 없음
    private record ContractOnlyEmbedder(EmbeddingContract contract) implements TextEmbedder {

        /** 추론은 쓰지 않음 */
        @Override
        public List<Embedding> embed(
                List<String> texts,
                EmbeddingRole role
        ) {

            throw new UnsupportedOperationException("contract only");
        }
    }
}
