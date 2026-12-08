package io.github.kangwooju.doclens.core.embedding.fixture;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Map;

import io.github.kangwooju.doclens.core.embedding.TextEmbedder;
import io.github.kangwooju.doclens.core.embedding.dto.Embedding;
import io.github.kangwooju.doclens.core.embedding.dto.EmbeddingContract;
import io.github.kangwooju.doclens.core.embedding.type.EmbeddingRole;

/**
 * pipeline과 Pack 시험용 가짜 임베딩
 * 접두어 붙인 입력의 SHA-256 연쇄로 만든 결정적 벡터, 모델 계약과 modelKey는 실제 모델과 다름
 */
public final class FakeTextEmbedder implements TextEmbedder {

    private static final int DIMENSION = 384;

    private static final String QUERY_PREFIX = "query: ";

    public static final EmbeddingContract CONTRACT = new EmbeddingContract(
            "doclens/fake-embedder",
            "fake",
            Map
                    .of(
                            "fake.bin",
                            "sha256:" + "0"
                                    .repeat(64)
                    ),
            DIMENSION,
            QUERY_PREFIX,
            "passage: ",
            "mean",
            "l2",
            512,
            "head-512",
            1,
            vector(QUERY_PREFIX + SELFTEST_QUERY)
    );

    /** 가짜 계약 */
    @Override
    public EmbeddingContract contract() {

        return CONTRACT;
    }

    /** 입력별 결정적 벡터, 토큰 수는 code point 수에 special token 2개 */
    @Override
    public List<Embedding> embed(
            List<String> texts,
            EmbeddingRole role
    ) {

        return texts
                .stream()
                .map(text -> CONTRACT
                        .prefix(role) + text)
                .map(input -> new Embedding(
                        vector(input),
                        input
                                .codePointCount(
                                        0,
                                        input
                                                .length()
                                ) + 2
                ))
                .toList();
    }

    // 입력 SHA-256 연쇄의 바이트를 [-1, 1]로 옮긴 L2 정규화 벡터
    private static float[] vector(String input) {

        try {
            MessageDigest digest = MessageDigest
                    .getInstance("SHA-256");
            ByteBuffer bytes = ByteBuffer
                    .allocate(DIMENSION);
            byte[] block = input
                    .getBytes(StandardCharsets.UTF_8);

            while (bytes
                    .hasRemaining()) {
                block = digest
                        .digest(block);
                bytes
                        .put(
                                block,
                                0,
                                Math
                                        .min(
                                                block.length,
                                                bytes
                                                        .remaining()
                                        )
                        );
            }

            float[] vector = new float[DIMENSION];
            double norm = 0;

            for (int index = 0; index < DIMENSION; index++) {
                vector[index] = bytes
                        .get(index) / 128f;
                norm += vector[index] * vector[index];
            }

            for (int index = 0; index < DIMENSION; index++) {
                vector[index] = (float) (vector[index] / Math
                        .sqrt(norm));
            }

            return vector;
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
