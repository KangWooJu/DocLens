package io.github.kangwooju.doclens.core.embedding;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.kangwooju.doclens.core.embedding.dto.Embedding;
import io.github.kangwooju.doclens.core.embedding.fixture.FakeTextEmbedder;
import io.github.kangwooju.doclens.core.embedding.type.EmbeddingRole;

@DisplayName("가짜 임베딩 adapter")
class FakeTextEmbedderTests {

    @Test
    @DisplayName("같은 입력은 다른 인스턴스에서도 같은 벡터")
    void isDeterministic() {

        List<Embedding> first = new FakeTextEmbedder()
                .embed(
                        List
                                .of(
                                        "스프링 부트",
                                        "actuator"
                                ),
                        EmbeddingRole.PASSAGE
                );
        List<Embedding> second = new FakeTextEmbedder()
                .embed(
                        List
                                .of(
                                        "스프링 부트",
                                        "actuator"
                                ),
                        EmbeddingRole.PASSAGE
                );

        for (int index = 0; index < 2; index++) {
            assertArrayEquals(
                    first
                            .get(index)
                            .vector(),
                    second
                            .get(index)
                            .vector()
            );
        }
    }

    @Test
    @DisplayName("계약 차원의 L2 정규화 벡터")
    void returnsNormalizedVectors() {

        float[] vector = new FakeTextEmbedder()
                .embed(
                        List
                                .of("actuator"),
                        EmbeddingRole.QUERY
                )
                .getFirst()
                .vector();
        double norm = 0;

        for (float value : vector) {
            norm += value * value;
        }

        assertEquals(
                FakeTextEmbedder.CONTRACT
                        .dimension(),
                vector.length
        );
        assertEquals(
                1.0,
                Math
                        .sqrt(norm),
                1e-5
        );
    }

    @Test
    @DisplayName("역할이 다르면 다른 벡터")
    void roleChangesVector() {

        FakeTextEmbedder embedder = new FakeTextEmbedder();

        assertFalse(Arrays
                .equals(
                        embedder
                                .embed(
                                        List
                                                .of("actuator"),
                                        EmbeddingRole.QUERY
                                )
                                .getFirst()
                                .vector(),
                        embedder
                                .embed(
                                        List
                                                .of("actuator"),
                                        EmbeddingRole.PASSAGE
                                )
                                .getFirst()
                                .vector()
                ));
    }

    @Test
    @DisplayName("selftest 기대 벡터는 가짜 adapter의 selftest 질의 결과")
    void selftestVectorMatchesEmbedder() {

        assertArrayEquals(
                FakeTextEmbedder.CONTRACT
                        .selftestVector(),
                new FakeTextEmbedder()
                        .embed(
                                List
                                        .of(TextEmbedder.SELFTEST_QUERY),
                                EmbeddingRole.QUERY
                        )
                        .getFirst()
                        .vector()
        );
    }
}
