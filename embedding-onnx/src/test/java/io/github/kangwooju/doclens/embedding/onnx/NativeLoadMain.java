package io.github.kangwooju.doclens.embedding.onnx;

import java.nio.file.Path;
import java.util.List;

import io.github.kangwooju.doclens.core.embedding.type.EmbeddingRole;
import io.github.kangwooju.doclens.embedding.onnx.fixture.TinyE5Fixture;

/**
 * 자식 JVM에서 작은 모델을 열어 한 번 임베딩하는 시험용 새 프로세스
 * 인자: 모델 디렉터리, 캐시 디렉터리, 성공하면 stdout에 LOADED
 */
public final class NativeLoadMain {

    /** 성공 표시 줄 */
    public static final String LOADED = "LOADED";

    // main 전용
    private NativeLoadMain() {
    }

    /** 네이티브 풀기, 모델 적재, 임베딩 한 번 */
    public static void main(String[] args) {

        try (OnnxTextEmbedder embedder = OnnxTextEmbedder
                .open(
                        TinyE5Fixture
                                .contract(),
                        Path
                                .of(args[0]),
                        Path
                                .of(args[1]),
                        1
                )) {
            embedder
                    .embed(
                            List
                                    .of("spring boot"),
                            EmbeddingRole.PASSAGE
                    );
        }

        System.out
                .println(LOADED);
    }
}
