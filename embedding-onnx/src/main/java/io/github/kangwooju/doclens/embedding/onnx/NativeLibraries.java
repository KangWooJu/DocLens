package io.github.kangwooju.doclens.embedding.onnx;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

import com.sun.jna.Library;
import com.sun.jna.Native;

import ai.onnxruntime.OrtEnvironment;
import io.github.kangwooju.doclens.core.embedding.exception.EmbeddingException;
import io.github.kangwooju.doclens.core.embedding.type.EmbeddingFailure;

/**
 * ONNX Runtime과 DJL 네이티브 위치를 DOCLENS_CACHE 아래로 고정
 * 시스템 속성은 JVM 전체에 한 번만 세우고, 처음 호출한 캐시 경로가 이김
 */
final class NativeLibraries {

    private static final String[] REQUIRED = {
            "onnxruntime",
            "onnxruntime4j_jni"
    };

    private static final String OPTIONAL = "onnxruntime_providers_shared";

    private static boolean prepared;

    // 정적 메서드 전용
    private NativeLibraries() {
    }

    // ORT 네이티브를 캐시에 풀고 ORT, DJL 시스템 속성 설정, ORT 클래스를 초기화하기 전에 불러야 함
    static synchronized void prepare(Path cacheDir) throws IOException {

        if (prepared) {
            return;
        }

        System
                .setProperty(
                        "jna.tmpdir",
                        cacheDir
                                .resolve("native")
                                .resolve("jna")
                                .toString()
                );
        disableOrtTelemetry();

        String version = OrtEnvironment.class
                .getPackage()
                .getImplementationVersion();

        if (version == null) {
            throw new EmbeddingException(
                    EmbeddingFailure.MODEL_UNAVAILABLE,
                    "ONNX Runtime jar has no Implementation-Version"
            );
        }

        String platform = platform();
        Path ortDir = cacheDir
                .resolve("native")
                .resolve("ort-" + version)
                .resolve(platform);
        Files
                .createDirectories(ortDir);

        for (String library : REQUIRED) {
            if (!extract(
                    platform,
                    library,
                    ortDir
            )) {
                throw new EmbeddingException(
                        EmbeddingFailure.MODEL_UNAVAILABLE,
                        "no ONNX Runtime native library " + library + " for " + platform
                );
            }
        }

        extract(
                platform,
                OPTIONAL,
                ortDir
        );

        System
                .setProperty(
                        "onnxruntime.native.path",
                        ortDir
                                .toString()
                );
        System
                .setProperty(
                        "DJL_CACHE_DIR",
                        cacheDir
                                .resolve("native")
                                .resolve("djl")
                                .toString()
                );
        System
                .setProperty(
                        "ai.djl.offline",
                        "true"
                );
        System
                .setProperty(
                        "OPT_OUT_TRACKING",
                        "true"
                );
        prepared = true;
    }

    // ORT 원격 수집 끄기, ORT 1.32 macOS, Linux 빌드는 기본으로 HOME 아래 deviceid와 onnxruntime.db를 쓰고 1DS로 보냄
    // 환경 변수 ORT_DISABLE_TELEMETRY로만 꺼지고(Java setTelemetry(false)로는 파일이 남음) ORT 네이티브 적재 전에 프로세스 환경에 넣어야 함
    // POSIX setenv만 사용, Windows는 ORT 원격 수집 경로가 달라 건너뜀
    private static void disableOrtTelemetry() {

        if (System
                .getProperty("os.name")
                .toLowerCase(Locale.ROOT)
                .contains("win")) {
            return;
        }

        if (Native
                .load(
                        "c",
                        CLibrary.class
                )
                .setenv(
                        "ORT_DISABLE_TELEMETRY",
                        "1",
                        1
                ) != 0) {
            throw new EmbeddingException(
                    EmbeddingFailure.MODEL_UNAVAILABLE,
                    "cannot set ORT_DISABLE_TELEMETRY"
            );
        }
    }

    // POSIX C 라이브러리의 setenv
    private interface CLibrary extends Library {

        /** 프로세스 환경 변수 쓰기, 성공이면 0 */
        int setenv(
                String name,
                String value,
                int overwrite
        );
    }

    // ORT jar의 네이티브 폴더 이름과 같은 운영체제-아키텍처
    private static String platform() {

        String os = System
                .getProperty("os.name")
                .toLowerCase(Locale.ROOT);
        String arch = System
                .getProperty("os.arch")
                .toLowerCase(Locale.ROOT);
        String osName = os
                .contains("mac")
                ? "osx"
                : os
                        .contains("win")
                        ? "win"
                        : "linux";
        String archName = arch
                .equals("amd64")
                || arch
                        .equals("x86_64")
                ? "x64"
                : arch;

        return osName + "-" + archName;
    }

    // jar 안 네이티브 하나를 임시 파일에 쓴 뒤 이동, 이미 있으면 그대로, jar에 없으면 false
    private static boolean extract(
            String platform,
            String library,
            Path targetDir
    ) throws IOException {

        String fileName = System
                .mapLibraryName(library);
        Path target = targetDir
                .resolve(fileName);

        if (Files
                .isRegularFile(target)) {
            return true;
        }

        try (InputStream input = OrtEnvironment.class
                .getResourceAsStream("/ai/onnxruntime/native/" + platform + "/" + fileName)) {
            if (input == null) {
                return false;
            }

            Path temp = Files
                    .createTempFile(
                            targetDir,
                            fileName,
                            ".part"
                    );

            try {
                Files
                        .copy(
                                input,
                                temp,
                                StandardCopyOption.REPLACE_EXISTING
                        );
                Files
                        .move(
                                temp,
                                target,
                                StandardCopyOption.ATOMIC_MOVE
                        );
            } catch (FileAlreadyExistsException exception) {
                // 다른 프로세스가 먼저 옮김
            } finally {
                Files
                        .deleteIfExists(temp);
            }

            return true;
        }
    }
}
