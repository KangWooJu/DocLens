package io.github.kangwooju.doclens.pipeline.embed.config;

import java.nio.file.Path;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.github.kangwooju.doclens.core.embedding.TextEmbedder;
import io.github.kangwooju.doclens.embedding.onnx.EmbeddingContracts;
import io.github.kangwooju.doclens.embedding.onnx.OnnxTextEmbedder;
import lombok.extern.slf4j.Slf4j;

/**
 * 임베딩이 켜졌을 때만 시작 시점에 모델을 엶, 파일 hash가 계약과 다르거나 selftest가 실패하면 시작 실패
 * 세션을 여는 시간은 `stage=EMBED_INIT` 로그로 따로 남기고 런타임 정보는 Pack에 넣지 않음
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
public class EmbeddingConfig {

    // 배포 계약 multilingual-e5-small의 ONNX 임베딩
    @Bean
    @ConditionalOnBooleanProperty("doclens.pipeline.embedding.enabled")
    TextEmbedder textEmbedder(
            @Value("${doclens.pipeline.embedding.model-dir}") Path modelDir,
            @Value("${doclens.pipeline.embedding.cache-dir}") Path cacheDir,
            @Value("${doclens.pipeline.embedding.threads}") int threads
    ) {

        log
                .info("stage=EMBED_INIT buildId=- start");

        long started = System
                .nanoTime();
        OnnxTextEmbedder embedder = OnnxTextEmbedder
                .open(
                        EmbeddingContracts
                                .multilingualE5Small(),
                        modelDir,
                        cacheDir,
                        threads
                );

        log
                .info(
                        "stage=EMBED_INIT buildId=- end ms={} os={} arch={} ort={} threads={} modelKey={}",
                        (System
                                .nanoTime() - started) / 1_000_000,
                        System
                                .getProperty("os.name"),
                        System
                                .getProperty("os.arch"),
                        OnnxTextEmbedder
                                .runtimeVersion(),
                        threads,
                        embedder
                                .contract()
                                .modelKey()
                );

        return embedder;
    }
}
