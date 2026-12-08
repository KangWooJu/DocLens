package io.github.kangwooju.doclens.embedding.onnx;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.github.kangwooju.doclens.core.embedding.dto.Embedding;
import io.github.kangwooju.doclens.core.pack.reader.PackReader;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 실제 multilingual-e5-small로 Python 기준 대조, 결정성, Pack 청크 토큰 수 분포
 * 모델과 기준 파일이 저장소 밖에 있어 로컬에서 ./gradlew :embedding-onnx:modelTest로만 실행
 */
@Tag("model")
@DisplayName("실제 e5-small 모델 parity와 결정성")
class ModelParityTests {

    private static final JsonMapper JSON = JsonMapper
            .builder()
            .build();

    private static final Path HOME = Path
            .of(System
                    .getProperty("user.home"));

    private static final Path MODEL_DIR = path(
            "DOCLENS_MODEL_DIR",
            HOME
                    .resolve("doclens-ops/models/multilingual-e5-small/ccc66d3bcd826f577e26b9a4072cc5fe3a7ad6a3")
    );

    private static final Path OUT = path(
            "DOCLENS_PARITY_DIR",
            HOME
                    .resolve("doclens-ops/bench/embedding-parity-20261209")
    );

    private static final Path PACK = path(
            "DOCLENS_PARITY_PACK",
            HOME
                    .resolve("doclens-ops/bench/retrieval/cache/packs/spring-boot-4.1.2/6cb5eb27-500b-4554-b199-0556ff483267/9032a135c27ba2e5cd4d4acee99dccd7786c5580157d48139cc80915a029e6fb.pack")
    );

    static OnnxTextEmbedder embedder;

    static List<Map<String, Object>> cases;

    // 실제 모델 adapter 열기와 Python 기준 읽기, 모델이나 기준이 없으면 건너뜀
    @BeforeAll
    static void open() throws IOException {

        assumeTrue(Files
                .isDirectory(MODEL_DIR));
        assumeTrue(Files
                .isRegularFile(OUT
                        .resolve("reference.json")));

        embedder = OnnxTextEmbedder
                .open(
                        EmbeddingContracts
                                .multilingualE5Small(),
                        MODEL_DIR,
                        OUT
                                .resolve("cache"),
                        4
                );
        Map<String, Object> reference = JSON
                .readValue(
                        OUT
                                .resolve("reference.json")
                                .toFile(),
                        new TypeReference<>() {
                        }
                );
        cases = cast(reference
                .get("cases"));
    }

    // adapter 닫기
    @AfterAll
    static void close() {

        if (embedder != null) {
            embedder
                    .close();
        }
    }

    @Test
    @DisplayName("50개 입력의 토큰 id, mask, 토큰 수 완전 일치, 코사인 0.99999 이상, 최대 절대 오차 1e-4 이하")
    void matchesPythonReference() throws IOException {

        List<Map<String, Object>> rows = new ArrayList<>();
        double minCosine = 1;
        double maxError = 0;
        int idMismatches = 0;
        int countMismatches = 0;

        for (Map<String, Object> reference : cases) {
            String input = (String) reference
                    .get("input");
            long[] expectedIds = longs(reference
                    .get("ids"));
            long[] actualIds = embedder
                    .tokenIds(input);
            Embedding embedding = embedder
                    .embedInputs(List
                            .of(input))
                    .getFirst();
            double[] compared = compare(
                    floats(reference
                            .get("vector")),
                    embedding
                            .vector()
            );
            boolean idsMatch = Arrays
                    .equals(
                            expectedIds,
                            actualIds
                    )
                    && longs(reference
                            .get("mask")).length == actualIds.length;
            boolean countMatch = ((Number) reference
                    .get("tokenCount"))
                    .intValue() == embedding
                            .tokenCount();

            minCosine = Math
                    .min(
                            minCosine,
                            compared[0]
                    );
            maxError = Math
                    .max(
                            maxError,
                            compared[1]
                    );
            idMismatches += idsMatch
                    ? 0
                    : 1;
            countMismatches += countMatch
                    ? 0
                    : 1;
            rows
                    .add(Map
                            .of(
                                    "tokenCount",
                                    embedding
                                            .tokenCount(),
                                    "idsMatch",
                                    idsMatch,
                                    "countMatch",
                                    countMatch,
                                    "cosine",
                                    compared[0],
                                    "maxAbsError",
                                    compared[1]
                            ));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result
                .put(
                        "cases",
                        rows
                                .size()
                );
        result
                .put(
                        "idMismatches",
                        idMismatches
                );
        result
                .put(
                        "countMismatches",
                        countMismatches
                );
        result
                .put(
                        "minCosine",
                        minCosine
                );
        result
                .put(
                        "maxAbsError",
                        maxError
                );
        result
                .put(
                        "runtime",
                        runtime()
                );
        result
                .put(
                        "rows",
                        rows
                );
        write(
                "java-parity.json",
                result
        );

        assertEquals(
                0,
                idMismatches
        );
        assertEquals(
                0,
                countMismatches
        );
        assertTrue(
                minCosine >= 0.99999,
                "min cosine " + minCosine
        );
        assertTrue(
                maxError <= 1e-4,
                "max abs error " + maxError
        );
    }

    @Test
    @DisplayName("같은 프로세스 두 번, 스레드 1과 4, 단독과 16개 섞인 묶음, 프로세스 간 결과 hash 기록")
    void isDeterministic() throws IOException {

        List<String> inputs = cases
                .stream()
                .map(reference -> (String) reference
                        .get("input"))
                .toList();
        List<float[]> first = singles(
                embedder,
                inputs
        );
        List<float[]> second = singles(
                embedder,
                inputs
        );
        List<float[]> oneThread;

        try (OnnxTextEmbedder single = OnnxTextEmbedder
                .open(
                        EmbeddingContracts
                                .multilingualE5Small(),
                        MODEL_DIR,
                        OUT
                                .resolve("cache"),
                        1
                )) {
            oneThread = singles(
                    single,
                    inputs
            );
        }

        List<String> mixedInputs = inputs
                .subList(
                        inputs
                                .size() - 16,
                        inputs
                                .size()
                );
        List<Embedding> mixed = embedder
                .embedInputs(mixedInputs);
        double mixedMinCosine = 1;
        double mixedMaxError = 0;
        int mixedBytesEqual = 0;

        for (int index = 0; index < mixedInputs
                .size(); index++) {
            float[] alone = first
                    .get(inputs
                            .size() - 16 + index);
            float[] batched = mixed
                    .get(index)
                    .vector();
            double[] compared = compare(
                    alone,
                    batched
            );
            mixedMinCosine = Math
                    .min(
                            mixedMinCosine,
                            compared[0]
                    );
            mixedMaxError = Math
                    .max(
                            mixedMaxError,
                            compared[1]
                    );
            mixedBytesEqual += Arrays
                    .equals(
                            alone,
                            batched
                    )
                    ? 1
                    : 0;
        }

        String hash = hash(first);
        Path runs = OUT
                .resolve("determinism-runs.jsonl");
        List<String> previous = Files
                .exists(runs)
                ? Files
                        .readAllLines(runs)
                : List
                        .of();
        Files
                .writeString(
                        runs,
                        JSON
                                .writeValueAsString(Map
                                        .of(
                                                "pid",
                                                ProcessHandle
                                                        .current()
                                                        .pid(),
                                                "threads",
                                                4,
                                                "sha256",
                                                hash
                                        )) + "\n",
                        StandardOpenOption.CREATE,
                        StandardOpenOption.APPEND
                );

        Map<String, Object> result = new LinkedHashMap<>();
        result
                .put(
                        "inputs",
                        inputs
                                .size()
                );
        result
                .put(
                        "sameProcessBytesEqual",
                        hash
                                .equals(hash(second))
                );
        result
                .put(
                        "threads1vs4BytesEqual",
                        hash
                                .equals(hash(oneThread))
                );
        result
                .put(
                        "mixedBatch16",
                        Map
                                .of(
                                        "bytesEqual",
                                        mixedBytesEqual,
                                        "minCosine",
                                        mixedMinCosine,
                                        "maxAbsError",
                                        mixedMaxError
                                )
                );
        result
                .put(
                        "crossProcessRuns",
                        previous
                                .size() + 1
                );
        result
                .put(
                        "crossProcessBytesEqual",
                        previous
                                .stream()
                                .allMatch(line -> line
                                        .contains(hash))
                );
        result
                .put(
                        "sha256",
                        hash
                );
        result
                .put(
                        "runtime",
                        runtime()
                );
        write(
                "java-determinism.json",
                result
        );

        assertEquals(
                hash,
                hash(second)
        );
        assertTrue(previous
                .stream()
                .allMatch(line -> line
                        .contains(hash)));
    }

    @Test
    @DisplayName("Pack 청크의 passage 입력 토큰 수 분포와 512 초과 수")
    void countsPackChunkTokens() throws Exception {

        assumeTrue(Files
                .isRegularFile(PACK));

        List<String> passages;

        try (PackReader reader = PackReader
                .open(PACK)) {
            passages = reader
                    .query(connection -> {
                        List<String> texts = new ArrayList<>();

                        try (Statement statement = connection
                                .createStatement();
                                ResultSet rows = statement
                                        .executeQuery("select heading_path, content from chunks order by rowid")) {
                            while (rows
                                    .next()) {
                                texts
                                        .add(rows
                                                .getString(1) + "\n\n" + rows
                                                        .getString(2));
                            }
                        }

                        return texts;
                    });
        }

        String prefix = EmbeddingContracts
                .multilingualE5Small()
                .passagePrefix();
        int[] counts = passages
                .stream()
                .mapToInt(text -> embedder
                        .tokenCount(prefix + text))
                .sorted()
                .toArray();
        long over = Arrays
                .stream(counts)
                .filter(count -> count > 512)
                .count();
        Map<String, Object> result = new LinkedHashMap<>();
        result
                .put(
                        "pack",
                        PACK
                                .getFileName()
                                .toString()
                );
        result
                .put(
                        "chunks",
                        counts.length
                );
        result
                .put(
                        "over512",
                        over
                );

        for (double quantile : new double[] {
                0,
                0.5,
                0.9,
                0.95,
                0.99,
                1
        }) {
            result
                    .put(
                            "p" + (int) (quantile * 100),
                            counts[(int) Math
                                    .min(
                                            counts.length - 1,
                                            Math
                                                    .floor(quantile * counts.length)
                                    )]
                    );
        }

        write(
                "token-counts.json",
                result
        );

        assertEquals(
                passages
                        .size(),
                counts.length
        );
    }

    // 입력마다 따로 임베딩한 벡터
    private static List<float[]> singles(
            OnnxTextEmbedder target,
            List<String> inputs
    ) {

        return inputs
                .stream()
                .map(input -> target
                        .embedInputs(List
                                .of(input))
                        .getFirst()
                        .vector())
                .toList();
    }

    // 벡터 전부의 float32 little-endian 바이트 SHA-256
    private static String hash(List<float[]> vectors) {

        try {
            MessageDigest digest = MessageDigest
                    .getInstance("SHA-256");

            for (float[] vector : vectors) {
                ByteBuffer bytes = ByteBuffer
                        .allocate(vector.length * Float.BYTES)
                        .order(ByteOrder.LITTLE_ENDIAN);
                bytes
                        .asFloatBuffer()
                        .put(vector);
                digest
                        .update(bytes
                                .array());
            }

            return HexFormat
                    .of()
                    .formatHex(digest
                            .digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    // 코사인과 원소 최대 절대 오차
    private static double[] compare(
            float[] expected,
            float[] actual
    ) {

        double dot = 0;
        double expectedNorm = 0;
        double actualNorm = 0;
        double maxError = 0;

        for (int index = 0; index < expected.length; index++) {
            dot += expected[index] * actual[index];
            expectedNorm += expected[index] * expected[index];
            actualNorm += actual[index] * actual[index];
            maxError = Math
                    .max(
                            maxError,
                            Math
                                    .abs(expected[index] - actual[index])
                    );
        }

        return new double[] {
                dot / Math
                        .sqrt(expectedNorm * actualNorm),
                maxError
        };
    }

    // 결과 폴더에 JSON 파일 하나
    private static void write(
            String name,
            Object value
    ) throws IOException {

        Files
                .writeString(
                        OUT
                                .resolve(name),
                        JSON
                                .writerWithDefaultPrettyPrinter()
                                .writeValueAsString(value) + "\n"
                );
    }

    // 운영체제, 아키텍처, Java 버전
    private static Map<String, String> runtime() {

        return Map
                .of(
                        "os",
                        System
                                .getProperty("os.name"),
                        "arch",
                        System
                                .getProperty("os.arch"),
                        "java",
                        System
                                .getProperty("java.version")
                );
    }

    // 환경변수가 있으면 그 경로, 없으면 기본 경로
    private static Path path(
            String variable,
            Path fallback
    ) {

        String value = System
                .getenv(variable);

        return value == null
                ? fallback
                : Path
                        .of(value);
    }

    // JSON 목록을 맵 목록으로
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> cast(Object value) {

        return (List<Map<String, Object>>) value;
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
