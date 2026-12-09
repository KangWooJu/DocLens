package io.github.kangwooju.doclens.embedding.onnx;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer;
import ai.onnxruntime.NodeInfo;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import ai.onnxruntime.TensorInfo;
import io.github.kangwooju.doclens.core.embedding.TextEmbedder;
import io.github.kangwooju.doclens.core.embedding.dto.Embedding;
import io.github.kangwooju.doclens.core.embedding.dto.EmbeddingContract;
import io.github.kangwooju.doclens.core.embedding.exception.EmbeddingException;
import io.github.kangwooju.doclens.core.embedding.type.EmbeddingFailure;
import io.github.kangwooju.doclens.core.embedding.type.EmbeddingRole;

/**
 * ONNX Runtime과 DJL HF 토크나이저로 계약대로 임베딩
 * 앞쪽 maxTokens 토큰, attention mask 1인 last_hidden_state의 mean pooling, L2 정규화, float32
 */
public final class OnnxTextEmbedder implements TextEmbedder, AutoCloseable {

    public static final String MODEL_FILE = "onnx/model.onnx";

    public static final String TOKENIZER_FILE = "tokenizer.json";

    private static final String INPUT_IDS = "input_ids";

    private static final String ATTENTION_MASK = "attention_mask";

    private static final String TOKEN_TYPE_IDS = "token_type_ids";

    private static final String OUTPUT = "last_hidden_state";

    private static final double SELFTEST_MIN_COSINE = 0.9999;

    private final EmbeddingContract contract;

    private final OrtEnvironment environment;

    private final OrtSession session;

    private final boolean tokenTypes;

    private final HuggingFaceTokenizer counter;

    private final HuggingFaceTokenizer truncator;

    // open 전용
    private OnnxTextEmbedder(
            EmbeddingContract contract,
            OrtEnvironment environment,
            OrtSession session,
            HuggingFaceTokenizer counter,
            HuggingFaceTokenizer truncator
    ) {

        this.contract = contract;
        this.environment = environment;
        this.session = session;
        this.tokenTypes = session
                .getInputNames()
                .contains(TOKEN_TYPE_IDS);
        this.counter = counter;
        this.truncator = truncator;
    }

    /**
     * 모델 폴더의 파일 hash 확인, 네이티브 준비, 세션과 토크나이저 열기, 입출력 이름 검사, selftest
     * 실패는 모두 EmbeddingException, 네이티브 적재 실패(LinkageError 포함)는 MODEL_UNAVAILABLE
     */
    public static OnnxTextEmbedder open(
            EmbeddingContract contract,
            Path modelDir,
            Path cacheDir,
            int threads
    ) {

        Path model = modelDir
                .resolve(MODEL_FILE);
        Path tokenizer = modelDir
                .resolve(TOKENIZER_FILE);
        verify(
                contract,
                MODEL_FILE,
                model
        );
        verify(
                contract,
                TOKENIZER_FILE,
                tokenizer
        );

        OrtSession session = null;
        HuggingFaceTokenizer counter = null;
        HuggingFaceTokenizer truncator = null;

        try {
            NativeLibraries
                    .prepare(cacheDir);

            OrtEnvironment environment = OrtEnvironment
                    .getEnvironment();

            try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
                options
                        .setIntraOpNumThreads(threads);
                options
                        .setInterOpNumThreads(1);
                options
                        .setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL);
                options
                        .setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
                session = environment
                        .createSession(
                                model
                                        .toString(),
                                options
                        );
            }

            checkSignature(
                    session,
                    contract
                            .dimension()
            );
            counter = HuggingFaceTokenizer
                    .newInstance(
                            tokenizer,
                            Map
                                    .of(
                                            "addSpecialTokens",
                                            "true",
                                            "truncation",
                                            "false",
                                            "padding",
                                            "false"
                                    )
                    );
            truncator = HuggingFaceTokenizer
                    .newInstance(
                            tokenizer,
                            Map
                                    .of(
                                            "addSpecialTokens",
                                            "true",
                                            "truncation",
                                            "true",
                                            "maxLength",
                                            String
                                                    .valueOf(contract
                                                            .maxTokens()),
                                            "padding",
                                            "false"
                                    )
                    );

            OnnxTextEmbedder embedder = new OnnxTextEmbedder(
                    contract,
                    environment,
                    session,
                    counter,
                    truncator
            );
            embedder
                    .selftest();

            return embedder;
        } catch (EmbeddingException exception) {
            closeQuietly(
                    session,
                    counter,
                    truncator
            );
            throw exception;
        } catch (OrtException | IOException | RuntimeException | LinkageError exception) {
            closeQuietly(
                    session,
                    counter,
                    truncator
            );
            throw new EmbeddingException(
                    EmbeddingFailure.MODEL_UNAVAILABLE,
                    "embedding model could not be loaded: " + exception,
                    exception
            );
        }
    }

    /** 주입받은 계약 */
    @Override
    public EmbeddingContract contract() {

        return contract;
    }

    /** 역할 접두어를 붙인 입력별 임베딩, 입력 순서 그대로 한 번의 세션 실행 */
    @Override
    public List<Embedding> embed(
            List<String> texts,
            EmbeddingRole role
    ) {

        String prefix = contract
                .prefix(role);

        return embedInputs(texts
                .stream()
                .map(text -> prefix + text)
                .toList());
    }

    /** jar manifest의 ONNX Runtime 버전, 없으면 unknown */
    public static String runtimeVersion() {

        String version = OrtEnvironment.class
                .getPackage()
                .getImplementationVersion();

        return version == null ? "unknown" : version;
    }

    /** 세션과 토크나이저 닫기 */
    @Override
    public void close() {

        closeQuietly(
                session,
                counter,
                truncator
        );
    }

    // 접두어까지 붙은 입력의 임베딩, parity 시험이 같은 원문을 넣으려고 패키지 범위
    List<Embedding> embedInputs(List<String> inputs) {

        if (inputs
                .isEmpty()) {
            return List
                    .of();
        }

        List<long[]> ids = new ArrayList<>();
        int sequence = 0;

        for (String input : inputs) {
            long[] tokens = tokenIds(input);
            ids
                    .add(tokens);
            sequence = Math
                    .max(
                            sequence,
                            tokens.length
                    );
        }

        int batch = inputs
                .size();
        long[] inputIds = new long[batch * sequence];
        long[] mask = new long[batch * sequence];

        for (int row = 0; row < batch; row++) {
            long[] tokens = ids
                    .get(row);

            for (int column = 0; column < tokens.length; column++) {
                inputIds[row * sequence + column] = tokens[column];
                mask[row * sequence + column] = 1;
            }
        }

        float[] hidden = run(
                inputIds,
                mask,
                new long[] {
                        batch,
                        sequence
                }
        );
        List<Embedding> embeddings = new ArrayList<>();

        for (int row = 0; row < batch; row++) {
            embeddings
                    .add(new Embedding(
                            meanPoolNormalize(
                                    hidden,
                                    mask,
                                    row,
                                    sequence,
                                    contract
                                            .dimension()
                            ),
                            tokenCount(inputs
                                    .get(row))
                    ));
        }

        return embeddings;
    }

    // 잘린 모델 입력 토큰 id, parity 시험이 Python과 대조하려고 패키지 범위
    long[] tokenIds(String input) {

        return truncator
                .encode(input)
                .getIds();
    }

    // 접두어와 special token을 포함한 잘리기 전 토큰 수
    int tokenCount(String input) {

        return counter
                .encode(input)
                .getIds().length;
    }

    // attention mask가 1인 행의 평균을 L2 정규화, 유한하지 않거나 norm이 0이면 INVALID_OUTPUT
    static float[] meanPoolNormalize(
            float[] hidden,
            long[] mask,
            int row,
            int sequence,
            int dimension
    ) {

        double[] sum = new double[dimension];
        int count = 0;

        for (int column = 0; column < sequence; column++) {
            if (mask[row * sequence + column] == 0) {
                continue;
            }

            int offset = (row * sequence + column) * dimension;

            for (int index = 0; index < dimension; index++) {
                sum[index] += hidden[offset + index];
            }

            count++;
        }

        double norm = 0;

        for (int index = 0; index < dimension; index++) {
            sum[index] /= count;
            norm += sum[index] * sum[index];
        }

        norm = Math
                .sqrt(norm);

        if (count == 0
                || !Double
                        .isFinite(norm)
                || norm == 0) {
            throw new EmbeddingException(
                    EmbeddingFailure.INVALID_OUTPUT,
                    "embedding is not finite or has zero norm"
            );
        }

        float[] vector = new float[dimension];

        for (int index = 0; index < dimension; index++) {
            vector[index] = (float) (sum[index] / norm);
        }

        return vector;
    }

    // 세션 한 번 실행, last_hidden_state를 [batch * sequence * dimension] 평면 배열로
    private float[] run(
            long[] inputIds,
            long[] mask,
            long[] shape
    ) {

        List<OnnxTensor> tensors = new ArrayList<>();

        try {
            Map<String, OnnxTensor> inputs = new HashMap<>();
            inputs
                    .put(
                            INPUT_IDS,
                            tensor(
                                    tensors,
                                    inputIds,
                                    shape
                            )
                    );
            inputs
                    .put(
                            ATTENTION_MASK,
                            tensor(
                                    tensors,
                                    mask,
                                    shape
                            )
                    );

            if (tokenTypes) {
                inputs
                        .put(
                                TOKEN_TYPE_IDS,
                                tensor(
                                        tensors,
                                        new long[inputIds.length],
                                        shape
                                )
                        );
            }

            try (OrtSession.Result result = session
                    .run(inputs)) {
                OnnxTensor output = (OnnxTensor) result
                        .get(OUTPUT)
                        .orElseThrow();
                long[] outputShape = output
                        .getInfo()
                        .getShape();

                if (outputShape.length != 3
                        || outputShape[0] != shape[0]
                        || outputShape[1] != shape[1]
                        || outputShape[2] != contract
                                .dimension()) {
                    throw new EmbeddingException(
                            EmbeddingFailure.INVALID_OUTPUT,
                            "unexpected output shape " + Arrays
                                    .toString(outputShape)
                    );
                }

                FloatBuffer buffer = output
                        .getFloatBuffer();
                float[] hidden = new float[buffer
                        .remaining()];
                buffer
                        .get(hidden);

                return hidden;
            }
        } catch (OrtException exception) {
            throw new EmbeddingException(
                    EmbeddingFailure.INVALID_OUTPUT,
                    "embedding session failed: " + exception
                            .getMessage(),
                    exception
            );
        } finally {
            tensors
                    .forEach(OnnxTensor::close);
        }
    }

    // int64 입력 텐서 하나, 닫을 목록에 등록
    private OnnxTensor tensor(
            List<OnnxTensor> tensors,
            long[] values,
            long[] shape
    ) throws OrtException {

        OnnxTensor tensor = OnnxTensor
                .createTensor(
                        environment,
                        LongBuffer
                                .wrap(values),
                        shape
                );
        tensors
                .add(tensor);

        return tensor;
    }

    // 고정 질의의 벡터와 계약 기대 벡터의 코사인 확인
    private void selftest() {

        float[] actual = embed(
                List
                        .of(SELFTEST_QUERY),
                EmbeddingRole.QUERY
        )
                .getFirst()
                .vector();
        float[] expected = contract
                .selftestVector();
        double dot = 0;
        double expectedNorm = 0;

        for (int index = 0; index < actual.length; index++) {
            dot += actual[index] * expected[index];
            expectedNorm += expected[index] * expected[index];
        }

        double cosine = dot / Math
                .sqrt(expectedNorm);

        if (!(cosine >= SELFTEST_MIN_COSINE)) {
            throw new EmbeddingException(
                    EmbeddingFailure.MODEL_UNAVAILABLE,
                    "embedding selftest failed, cosine " + cosine
            );
        }
    }

    // 입력은 input_ids, attention_mask와 선택 token_type_ids만, 출력 last_hidden_state의 마지막 차원은 계약 차원
    private static void checkSignature(
            OrtSession session,
            int dimension
    ) throws OrtException {

        Set<String> names = session
                .getInputNames();

        if (!names
                .contains(INPUT_IDS)
                || !names
                        .contains(ATTENTION_MASK)
                || !Set
                        .of(
                                INPUT_IDS,
                                ATTENTION_MASK,
                                TOKEN_TYPE_IDS
                        )
                        .containsAll(names)) {
            throw new EmbeddingException(
                    EmbeddingFailure.MODEL_UNAVAILABLE,
                    "unexpected model inputs " + names
            );
        }

        NodeInfo output = session
                .getOutputInfo()
                .get(OUTPUT);

        if (output == null
                || !(output
                        .getInfo() instanceof TensorInfo info)
                || info
                        .getShape().length != 3
                || info
                        .getShape()[2] != dimension) {
            throw new EmbeddingException(
                    EmbeddingFailure.MODEL_UNAVAILABLE,
                    "model has no " + OUTPUT + " output of dimension " + dimension + ", outputs " + session
                            .getOutputNames()
            );
        }
    }

    // 계약의 파일 hash와 모델 폴더 파일 비교, 없으면 MODEL_NOT_INSTALLED, 다르면 MODEL_MISMATCH
    private static void verify(
            EmbeddingContract contract,
            String name,
            Path file
    ) {

        String expected = contract
                .files()
                .get(name);

        if (expected == null) {
            throw new EmbeddingException(
                    EmbeddingFailure.MODEL_MISMATCH,
                    "embedding contract has no hash for " + name
            );
        }

        if (!Files
                .isRegularFile(file)) {
            throw new EmbeddingException(
                    EmbeddingFailure.MODEL_NOT_INSTALLED,
                    "embedding model file not found: " + file
            );
        }

        String actual;

        try (InputStream input = new DigestInputStream(
                Files
                        .newInputStream(file),
                MessageDigest
                        .getInstance("SHA-256")
        )) {
            input
                    .transferTo(OutputStream
                            .nullOutputStream());
            actual = "sha256:" + HexFormat
                    .of()
                    .formatHex(((DigestInputStream) input)
                            .getMessageDigest()
                            .digest());
        } catch (IOException | NoSuchAlgorithmException exception) {
            throw new EmbeddingException(
                    EmbeddingFailure.MODEL_UNAVAILABLE,
                    "embedding model file could not be read: " + file,
                    exception
            );
        }

        if (!expected
                .equals(actual)) {
            throw new EmbeddingException(
                    EmbeddingFailure.MODEL_MISMATCH,
                    name + " hash " + actual + " does not match contract " + expected
            );
        }
    }

    // 열린 자원만 닫음
    private static void closeQuietly(
            OrtSession session,
            HuggingFaceTokenizer counter,
            HuggingFaceTokenizer truncator
    ) {

        try {
            if (session != null) {
                session
                        .close();
            }
        } catch (OrtException exception) {
            // 닫기 실패는 무시
        }

        if (counter != null) {
            counter
                    .close();
        }

        if (truncator != null) {
            truncator
                    .close();
        }
    }
}
