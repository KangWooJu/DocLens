package io.github.kangwooju.doclens.embedding.onnx;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.kangwooju.doclens.core.embedding.TextEmbedder;
import io.github.kangwooju.doclens.core.embedding.dto.Embedding;
import io.github.kangwooju.doclens.core.embedding.dto.EmbeddingContract;
import io.github.kangwooju.doclens.core.embedding.exception.EmbeddingException;
import io.github.kangwooju.doclens.core.embedding.type.EmbeddingFailure;
import io.github.kangwooju.doclens.core.embedding.type.EmbeddingRole;
import io.github.kangwooju.doclens.embedding.onnx.fixture.TinyE5Fixture;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("ONNX 임베딩 adapter(작은 384차원 모델)")
class OnnxTextEmbedderTests {

    @TempDir
    static Path root;

    static Path modelDir;

    static Path cacheDir;

    static OnnxTextEmbedder embedder;

    static List<Map<String, Object>> expected;

    // 작은 모델 설치와 adapter 열기, 기대값 읽기
    @BeforeAll
    static void open() throws IOException {

        modelDir = TinyE5Fixture
                .install(root
                        .resolve("model"));
        cacheDir = root
                .resolve("cache");
        embedder = OnnxTextEmbedder
                .open(
                        TinyE5Fixture
                                .contract(),
                        modelDir,
                        cacheDir,
                        2
                );

        try (InputStream input = TinyE5Fixture
                .resource("expected.json")) {
            expected = JsonMapper
                    .builder()
                    .build()
                    .readValue(
                            input,
                            new TypeReference<>() {
                            }
                    );
        }
    }

    // adapter 닫기
    @AfterAll
    static void close() {

        embedder
                .close();
    }

    @Test
    @DisplayName("numpy 기준과 토큰 id, 토큰 수, 벡터 일치, 513 토큰 이상 입력은 앞 512 토큰")
    void matchesNumpyReference() {

        for (Map<String, Object> reference : expected) {
            String input = (String) reference
                    .get("input");
            Embedding embedding = embedder
                    .embedInputs(List
                            .of(input))
                    .getFirst();

            assertArrayEquals(
                    longs(reference
                            .get("ids")),
                    embedder
                            .tokenIds(input),
                    input
            );
            assertEquals(
                    ((Number) reference
                            .get("tokenCount"))
                            .intValue(),
                    embedding
                            .tokenCount(),
                    input
            );
            assertClose(
                    floats(reference
                            .get("vector")),
                    embedding
                            .vector()
            );
        }

        assertEquals(
                512,
                embedder
                        .tokenIds((String) expected
                                .getLast()
                                .get("input")).length
        );
    }

    @Test
    @DisplayName("길이가 다른 입력을 한 묶음으로 넣어도 단독 결과와 같음")
    void batchIsInvariantToPadding() {

        List<String> inputs = expected
                .stream()
                .map(reference -> (String) reference
                        .get("input"))
                .toList();
        List<Embedding> batch = embedder
                .embedInputs(inputs);

        for (int index = 0; index < inputs
                .size(); index++) {
            assertClose(
                    embedder
                            .embedInputs(List
                                    .of(inputs
                                            .get(index)))
                            .getFirst()
                            .vector(),
                    batch
                            .get(index)
                            .vector()
            );
        }
    }

    @Test
    @DisplayName("역할 접두어를 붙여 selftest 질의 기대 벡터 재현")
    void addsRolePrefix() {

        assertClose(
                TinyE5Fixture
                        .contract()
                        .selftestVector(),
                embedder
                        .embed(
                                List
                                        .of(TextEmbedder.SELFTEST_QUERY),
                                EmbeddingRole.QUERY
                        )
                        .getFirst()
                        .vector()
        );
    }

    @Test
    @DisplayName("모델 파일이 없으면 MODEL_NOT_INSTALLED, hash가 다르면 MODEL_MISMATCH")
    void rejectsMissingOrChangedFiles(@TempDir Path dir) throws IOException {

        assertFailure(
                EmbeddingFailure.MODEL_NOT_INSTALLED,
                TinyE5Fixture
                        .contract(),
                dir
        );

        TinyE5Fixture
                .install(dir);
        Files
                .writeString(
                        dir
                                .resolve(OnnxTextEmbedder.TOKENIZER_FILE),
                        " ",
                        StandardOpenOption.APPEND
                );

        assertFailure(
                EmbeddingFailure.MODEL_MISMATCH,
                TinyE5Fixture
                        .contract(),
                dir
        );
    }

    @Test
    @DisplayName("출력 이름이 last_hidden_state가 아니거나 차원이 다르면 적재 실패")
    void rejectsUnexpectedOutput(@TempDir Path dir) throws IOException {

        TinyE5Fixture
                .install(dir);

        try (InputStream input = TinyE5Fixture
                .resource("wrong-output/" + OnnxTextEmbedder.MODEL_FILE)) {
            Files
                    .copy(
                            input,
                            dir
                                    .resolve(OnnxTextEmbedder.MODEL_FILE),
                            StandardCopyOption.REPLACE_EXISTING
                    );
        }

        assertFailure(
                EmbeddingFailure.MODEL_UNAVAILABLE,
                withFiles(
                        TinyE5Fixture
                                .contract(),
                        dir,
                        384
                ),
                dir
        );
        assertFailure(
                EmbeddingFailure.MODEL_UNAVAILABLE,
                withFiles(
                        TinyE5Fixture
                                .contract(),
                        modelDir,
                        768
                ),
                modelDir
        );
    }

    @Test
    @DisplayName("selftest 기대 벡터와 다르면 MODEL_UNAVAILABLE")
    void rejectsSelftestMismatch() {

        EmbeddingContract contract = TinyE5Fixture
                .contract();
        float[] other = new float[384];
        other[0] = 1f;

        assertFailure(
                EmbeddingFailure.MODEL_UNAVAILABLE,
                copy(
                        contract,
                        contract
                                .files(),
                        384,
                        other
                ),
                modelDir
        );
    }

    @Test
    @DisplayName("유한하지 않거나 norm이 0인 pooling 결과는 INVALID_OUTPUT")
    void rejectsInvalidPooling() {

        EmbeddingException zero = assertThrows(
                EmbeddingException.class,
                () -> OnnxTextEmbedder
                        .meanPoolNormalize(
                                new float[4],
                                new long[] {
                                        1,
                                        1
                                },
                                0,
                                2,
                                2
                        )
        );
        EmbeddingException nan = assertThrows(
                EmbeddingException.class,
                () -> OnnxTextEmbedder
                        .meanPoolNormalize(
                                new float[] {
                                        Float.NaN,
                                        1f
                                },
                                new long[] {
                                        1
                                },
                                0,
                                1,
                                2
                        )
        );

        assertEquals(
                EmbeddingFailure.INVALID_OUTPUT,
                zero
                        .failure()
        );
        assertEquals(
                EmbeddingFailure.INVALID_OUTPUT,
                nan
                        .failure()
        );
    }

    @Test
    @DisplayName("mean pooling은 mask가 0인 위치를 빼고 평균")
    void poolsOnlyMaskedTokens() {

        assertArrayEquals(
                new float[] {
                        0.6f,
                        0.8f
                },
                OnnxTextEmbedder
                        .meanPoolNormalize(
                                new float[] {
                                        3f,
                                        4f,
                                        100f,
                                        -100f
                                },
                                new long[] {
                                        1,
                                        0
                                },
                                0,
                                2,
                                2
                        ),
                1e-6f
        );
    }

    @Test
    @DisplayName("네이티브는 캐시 폴더에만 풀리고 임시 폴더에 ORT 라이브러리가 남지 않음")
    void writesNativesOnlyInCache() throws IOException {

        Path ortDir = Path
                .of(System
                        .getProperty("onnxruntime.native.path"));

        assertTrue(ortDir
                .startsWith(cacheDir));
        assertTrue(Files
                .isRegularFile(ortDir
                        .resolve(System
                                .mapLibraryName("onnxruntime"))));
        assertTrue(count(
                cacheDir
                        .resolve("native")
                        .resolve("djl"),
                System
                        .mapLibraryName("tokenizers")
        ) > 0);
        assertEquals(
                0,
                ortTempLibraries()
        );
    }

    @Test
    @DisplayName("적재와 임베딩 중 System.out에 쓰지 않음")
    void writesNothingToStdout() {

        PrintStream original = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System
                .setOut(new PrintStream(captured));

        try (OnnxTextEmbedder other = OnnxTextEmbedder
                .open(
                        TinyE5Fixture
                                .contract(),
                        modelDir,
                        cacheDir,
                        1
                )) {
            other
                    .embed(
                            List
                                    .of("spring boot"),
                            EmbeddingRole.PASSAGE
                    );
        } finally {
            System
                    .setOut(original);
        }

        assertEquals(
                0,
                captured
                        .size()
        );
    }

    // 적재 실패 종류 확인
    private static void assertFailure(
            EmbeddingFailure failure,
            EmbeddingContract contract,
            Path dir
    ) {

        EmbeddingException exception = assertThrows(
                EmbeddingException.class,
                () -> OnnxTextEmbedder
                        .open(
                                contract,
                                dir,
                                cacheDir,
                                1
                        )
                        .close()
        );

        assertEquals(
                failure,
                exception
                        .failure(),
                exception
                        .getMessage()
        );
    }

    // 코사인 0.99999 이상, 원소 최대 절대 오차 1e-4 이하
    private static void assertClose(
            float[] expectedVector,
            float[] actualVector
    ) {

        double dot = 0;
        double expectedNorm = 0;
        double actualNorm = 0;
        double maxError = 0;

        for (int index = 0; index < expectedVector.length; index++) {
            dot += expectedVector[index] * actualVector[index];
            expectedNorm += expectedVector[index] * expectedVector[index];
            actualNorm += actualVector[index] * actualVector[index];
            maxError = Math
                    .max(
                            maxError,
                            Math
                                    .abs(expectedVector[index] - actualVector[index])
                    );
        }

        assertEquals(
                expectedVector.length,
                actualVector.length
        );
        assertTrue(dot / Math
                .sqrt(expectedNorm * actualNorm) >= 0.99999);
        assertTrue(maxError <= 1e-4);
    }

    // 모델 폴더 파일 hash로 바꾼 계약, 차원이 다르면 selftest 벡터도 그 길이
    private static EmbeddingContract withFiles(
            EmbeddingContract contract,
            Path dir,
            int dimension
    ) {

        return copy(
                contract,
                Map
                        .of(
                                OnnxTextEmbedder.MODEL_FILE,
                                sha256(dir
                                        .resolve(OnnxTextEmbedder.MODEL_FILE)),
                                OnnxTextEmbedder.TOKENIZER_FILE,
                                sha256(dir
                                        .resolve(OnnxTextEmbedder.TOKENIZER_FILE))
                        ),
                dimension,
                dimension == contract
                        .dimension()
                        ? contract
                                .selftestVector()
                        : new float[dimension]
        );
    }

    // 파일 hash, 차원, selftest 벡터만 바꾼 계약 사본
    private static EmbeddingContract copy(
            EmbeddingContract contract,
            Map<String, String> files,
            int dimension,
            float[] selftestVector
    ) {

        return new EmbeddingContract(
                contract
                        .model(),
                contract
                        .revision(),
                files,
                dimension,
                contract
                        .queryPrefix(),
                contract
                        .passagePrefix(),
                contract
                        .pooling(),
                contract
                        .normalization(),
                contract
                        .maxTokens(),
                contract
                        .truncation(),
                contract
                        .inputFormatVersion(),
                selftestVector
        );
    }

    // 파일 SHA-256, `sha256:` 접두어
    private static String sha256(Path file) {

        try {
            return "sha256:" + HexFormat
                    .of()
                    .formatHex(MessageDigest
                            .getInstance("SHA-256")
                            .digest(Files
                                    .readAllBytes(file)));
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    // 폴더 아래 같은 이름 파일 수
    private static long count(
            Path dir,
            String fileName
    ) throws IOException {

        if (!Files
                .isDirectory(dir)) {
            return 0;
        }

        try (Stream<Path> files = Files
                .walk(dir)) {
            return files
                    .filter(file -> file
                            .getFileName()
                            .toString()
                            .equals(fileName))
                    .count();
        }
    }

    // ORT가 java.io.tmpdir에 만드는 onnxruntime-java 폴더 안 라이브러리 수
    private static long ortTempLibraries() throws IOException {

        try (Stream<Path> dirs = Files
                .list(Path
                        .of(System
                                .getProperty("java.io.tmpdir")))) {
            List<Path> ortDirs = dirs
                    .filter(dir -> dir
                            .getFileName()
                            .toString()
                            .startsWith("onnxruntime-java"))
                    .toList();
            long libraries = 0;

            for (Path dir : ortDirs) {
                libraries += count(
                        dir,
                        System
                                .mapLibraryName("onnxruntime")
                ) + count(
                        dir,
                        System
                                .mapLibraryName("onnxruntime4j_jni")
                );
            }

            return libraries;
        }
    }

    // JSON 숫자 목록을 long 배열로
    private static long[] longs(Object values) {

        return ((List<?>) values)
                .stream()
                .mapToLong(value -> ((Number) value)
                        .longValue())
                .toArray();
    }

    // JSON 숫자 목록을 float 배열로
    private static float[] floats(Object values) {

        List<?> list = (List<?>) values;
        float[] result = new float[list
                .size()];

        for (int index = 0; index < result.length; index++) {
            result[index] = ((Number) list
                    .get(index))
                    .floatValue();
        }

        return result;
    }
}
