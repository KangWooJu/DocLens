package io.github.kangwooju.doclens.embedding.onnx;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.kangwooju.doclens.core.embedding.dto.EmbeddingContract;
import io.github.kangwooju.doclens.core.embedding.fixture.FakeTextEmbedder;
import io.github.kangwooju.doclens.embedding.onnx.fixture.TinyE5Fixture;

@DisplayName("배포 모델 계약 값")
class EmbeddingContractsTests {

    @Test
    @DisplayName("multilingual-e5-small 계약의 modelKey 고정")
    void pinsRealModelKey() {

        EmbeddingContract contract = EmbeddingContracts
                .multilingualE5Small();

        assertEquals(
                "sha256:de8f265ef64a80615389630b4c7c8fc42965532653f38bf0702984c89b75ff27",
                contract
                        .modelKey()
        );
        assertEquals(
                Set
                        .of(
                                OnnxTextEmbedder.MODEL_FILE,
                                OnnxTextEmbedder.TOKENIZER_FILE
                        ),
                contract
                        .files()
                        .keySet()
        );
        assertEquals(
                384,
                contract
                        .selftestVector().length
        );
    }

    @Test
    @DisplayName("가짜 adapter와 작은 fixture 모델의 modelKey는 배포 모델과 다름")
    void otherContractsHaveOtherModelKeys() {

        String real = EmbeddingContracts
                .multilingualE5Small()
                .modelKey();

        assertNotEquals(
                real,
                FakeTextEmbedder.CONTRACT
                        .modelKey()
        );
        assertNotEquals(
                real,
                TinyE5Fixture
                        .contract()
                        .modelKey()
        );
    }
}
