package io.github.kangwooju.doclens.mcp.global.cache;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;

/**
 * DocLens 로컬 캐시 루트, DOCLENS_CACHE가 없으면 OS 기본 캐시 경로
 * 공개 채널을 쓰면 설치 Pack, 임시 파일, 잠금, 갱신 기록은 channels/<URL sha256 앞 12자> 아래, 로그와 모델은 루트 그대로
 */
public final class CacheDirectory {

    /** 캐시 루트 지정 환경 변수 이름 */
    public static final String ENVIRONMENT_VARIABLE = "DOCLENS_CACHE";

    private static final int CHANNEL_HASH_LENGTH = 12;

    private final Path root;

    private final Path installRoot;

    /** 절대 경로만 허용, 정규화한 경로 보관 */
    public CacheDirectory(Path root) {

        if (root == null || !root
                .isAbsolute()) {
            throw new IllegalStateException("cache root must be an absolute path");
        }

        this.root = root
                .normalize();
        this.installRoot = this.root;
    }

    // 채널 하위 디렉터리를 설치 위치로 쓰는 캐시
    private CacheDirectory(
            Path root,
            Path installRoot
    ) {

        this.root = root;
        this.installRoot = installRoot;
    }

    /** 환경 변수와 OS 정보 기준의 캐시 루트 결정 */
    public static CacheDirectory resolve(
            Map<String, String> environment,
            String osName,
            String userHome
    ) {

        Path configured = absolutePath(
                environment,
                ENVIRONMENT_VARIABLE
        );

        if (configured != null) {
            return new CacheDirectory(configured);
        }

        if (hasText(environment
                .get(ENVIRONMENT_VARIABLE))) {
            throw new IllegalStateException(ENVIRONMENT_VARIABLE + " must be an absolute path");
        }

        if (!hasText(userHome)) {
            throw new IllegalStateException("user.home is not set; set " + ENVIRONMENT_VARIABLE);
        }

        Path home = Path
                .of(userHome);
        String os = hasText(osName)
                ? osName
                        .toLowerCase(Locale.ROOT)
                : "";

        if (os
                .startsWith("mac")) {
            return new CacheDirectory(home
                    .resolve("Library/Caches/doclens"));
        }

        if (os
                .startsWith("windows")) {
            Path localAppData = absolutePath(
                    environment,
                    "LOCALAPPDATA"
            );
            Path base = localAppData != null
                    ? localAppData
                    : home
                            .resolve("AppData/Local");

            return new CacheDirectory(base
                    .resolve("doclens/cache"));
        }

        Path xdgCacheHome = absolutePath(
                environment,
                "XDG_CACHE_HOME"
        );
        Path base = xdgCacheHome != null
                ? xdgCacheHome
                : home
                        .resolve(".cache");

        return new CacheDirectory(base
                .resolve("doclens"));
    }

    /** 채널 URL별 하위 디렉터리에 설치하는 캐시, URL이 없으면 그대로 */
    public CacheDirectory forChannel(String channelUrl) {

        if (channelUrl == null) {
            return this;
        }

        try {
            String hash = HexFormat
                    .of()
                    .formatHex(MessageDigest
                            .getInstance("SHA-256")
                            .digest(channelUrl
                                    .getBytes(StandardCharsets.UTF_8)));

            return new CacheDirectory(
                    root,
                    root
                            .resolve("channels")
                            .resolve(hash
                                    .substring(
                                            0,
                                            CHANNEL_HASH_LENGTH
                                    ))
            );
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    /** 캐시 루트 */
    public Path root() {

        return root;
    }

    /** 로그 디렉터리 */
    public Path logs() {

        return root
                .resolve("logs");
    }

    /** 설치 Pack 디렉터리(`packs/<packId>/<buildId>/<sha256>.pack`) */
    public Path packs() {

        return installRoot
                .resolve("packs");
    }

    /** 설치 임시 파일 디렉터리 */
    public Path tmp() {

        return installRoot
                .resolve("tmp");
    }

    /** 여러 서버 프로세스가 함께 쓰는 설치 잠금 파일 */
    public Path installLock() {

        return installRoot
                .resolve("install.lock");
    }

    /** packId별 갱신 상태 기록 파일 */
    public Path updateState() {

        return installRoot
                .resolve("update-state.json");
    }

    // 환경 변수 값이 절대 경로일 때만 Path, 그 밖에는 null
    private static Path absolutePath(
            Map<String, String> environment,
            String name
    ) {

        String value = environment
                .get(name);

        if (!hasText(value)) {
            return null;
        }

        Path path = Path
                .of(value);

        return path
                .isAbsolute()
                ? path
                : null;
    }

    // null이 아니고 공백만이 아닌 문자열 여부
    private static boolean hasText(String value) {

        return value != null && !value
                .isBlank();
    }
}
