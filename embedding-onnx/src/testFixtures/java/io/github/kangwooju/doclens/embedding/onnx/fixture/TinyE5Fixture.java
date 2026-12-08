package io.github.kangwooju.doclens.embedding.onnx.fixture;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import io.github.kangwooju.doclens.core.embedding.dto.EmbeddingContract;
import io.github.kangwooju.doclens.embedding.onnx.EmbeddingContracts;
import io.github.kangwooju.doclens.embedding.onnx.OnnxTextEmbedder;

/**
 * CI용 384차원 작은 ONNX 모델과 토크나이저, 그 계약 값
 * 파일은 scripts/make_tiny_model.py가 만들고, 실제 ORT와 DJL 경로를 그대로 탐
 */
public final class TinyE5Fixture {

    private static final String ROOT = "/tiny-e5/";

    // 정적 메서드 전용
    private TinyE5Fixture() {
    }

    /** 작은 모델의 계약, 파일 hash와 selftest 기대 벡터 포함 */
    public static EmbeddingContract contract() {

        try (InputStream input = resource("contract.json")) {
            return EmbeddingContracts
                    .read(input);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /** 모델 폴더 배치(onnx/model.onnx, tokenizer.json)로 복사한 경로 */
    public static Path install(Path modelDir) {

        try {
            for (String name : new String[] {
                    OnnxTextEmbedder.MODEL_FILE,
                    OnnxTextEmbedder.TOKENIZER_FILE
            }) {
                Path target = modelDir
                        .resolve(name);
                Files
                        .createDirectories(target
                                .getParent());

                try (InputStream input = resource(name)) {
                    Files
                            .copy(
                                    input,
                                    target,
                                    StandardCopyOption.REPLACE_EXISTING
                            );
                }
            }

            return modelDir;
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /** fixture 폴더의 자원 하나 */
    public static InputStream resource(String name) {

        InputStream input = TinyE5Fixture.class
                .getResourceAsStream(ROOT + name);

        if (input == null) {
            throw new IllegalStateException("missing fixture resource " + name);
        }

        return input;
    }
}
