package io.github.kangwooju.doclens.embedding.onnx;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.kangwooju.doclens.embedding.onnx.fixture.TinyE5Fixture;

@DisplayName("ORT 네이티브 풀기 중단 흔적")
class NativeExtractionTests {

    private static final long CHILD_TIMEOUT_SECONDS = 60;

    @TempDir
    Path root;

    @Test
    @DisplayName("m3 대상 라이브러리 없이 오래된 .part와 잘린 .part만 남은 캐시: 다음 적재가 다시 풀어 성공, 라이브러리 bytes는 처음과 같음")
    void loadsOverLeftoverPartFiles() throws Exception {

        Path modelDir = TinyE5Fixture
                .install(root
                        .resolve("model"));
        Path cacheDir = root
                .resolve("cache");

        load(
                modelDir,
                cacheDir
        );

        Path ortDir = ortDir(cacheDir);
        Map<Path, byte[]> libraries = new LinkedHashMap<>();

        try (Stream<Path> files = Files
                .list(ortDir)) {
            for (Path library : files
                    .sorted()
                    .toList()) {
                libraries
                        .put(
                                library,
                                Files
                                        .readAllBytes(library)
                        );
            }
        }

        assertFalse(libraries
                .isEmpty());

        for (Map.Entry<Path, byte[]> library : libraries
                .entrySet()) {
            String fileName = library
                    .getKey()
                    .getFileName()
                    .toString();
            byte[] bytes = library
                    .getValue();

            Files
                    .delete(library
                            .getKey());
            Files
                    .write(
                            ortDir
                                    .resolve(fileName + "1111111111.part"),
                            bytes
                    );
            Files
                    .write(
                            ortDir
                                    .resolve(fileName + "2222222222.part"),
                            Arrays
                                    .copyOf(
                                            bytes,
                                            bytes.length / 2
                                    )
                    );
        }

        load(
                modelDir,
                cacheDir
        );

        for (Map.Entry<Path, byte[]> library : libraries
                .entrySet()) {
            assertArrayEquals(
                    library
                            .getValue(),
                    Files
                            .readAllBytes(library
                                    .getKey())
            );
        }
    }

    // 자식 JVM에서 모델 적재와 임베딩 한 번, 성공 줄과 종료 코드 0 확인
    private static void load(
            Path modelDir,
            Path cacheDir
    ) throws IOException, InterruptedException {

        String classpath = System
                .getProperty("doclens.test.embeddingClasspath");

        assertNotNull(
                classpath,
                "doclens.test.embeddingClasspath is set by embedding-onnx/build.gradle.kts"
        );

        Process process = new ProcessBuilder(
                ProcessHandle
                        .current()
                        .info()
                        .command()
                        .orElse("java"),
                "-cp",
                classpath,
                NativeLoadMain.class
                        .getName(),
                modelDir
                        .toString(),
                cacheDir
                        .toString()
        )
                .redirectErrorStream(true)
                .start();

        try {
            String output = new String(
                    process
                            .getInputStream()
                            .readAllBytes(),
                    StandardCharsets.UTF_8
            );

            assertTrue(
                    process
                            .waitFor(
                                    CHILD_TIMEOUT_SECONDS,
                                    TimeUnit.SECONDS
                            ),
                    output
            );
            assertEquals(
                    0,
                    process
                            .exitValue(),
                    output
            );
            assertTrue(
                    output
                            .lines()
                            .toList()
                            .contains(NativeLoadMain.LOADED),
                    output
            );
        } finally {
            process
                    .destroyForcibly();
        }
    }

    // 캐시 아래 ORT 버전, 플랫폼 디렉터리 하나
    private static Path ortDir(Path cacheDir) throws IOException {

        try (Stream<Path> files = Files
                .find(
                        cacheDir
                                .resolve("native"),
                        2,
                        (path, attributes) -> attributes
                                .isDirectory() && path
                                        .getParent()
                                        .getFileName()
                                        .toString()
                                        .startsWith("ort-")
                )) {
            List<Path> directories = files
                    .toList();

            assertEquals(
                    1,
                    directories
                            .size(),
                    directories
                            .toString()
            );

            return directories
                    .getFirst();
        }
    }
}
