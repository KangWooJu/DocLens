package io.github.kangwooju.doclens.mcp.pack;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

import io.github.kangwooju.doclens.core.pack.dto.PackMeta;
import io.github.kangwooju.doclens.core.pack.dto.PackWriteResult;
import io.github.kangwooju.doclens.core.pack.fixture.TestPacks;
import io.github.kangwooju.doclens.mcp.global.mcp.dto.ServerIdentity;

/**
 * 시험용 Pack을 캐시 설치 경로 `packs/<packId>/<buildId>/<sha256>.pack`에 놓는 도우미
 */
public final class PackInstalls {

    /** 검증 기록을 쓰지도 믿지도 않는 개발 빌드 서버 정보 */
    public static final ServerIdentity DEV = new ServerIdentity(
            "doclens",
            "dev",
            "2025-06-18"
    );

    /** 검증 기록을 쓰고 믿는 출시 서버 정보 */
    public static final ServerIdentity RELEASE = new ServerIdentity(
            "doclens",
            "1.0.0",
            "2025-06-18"
    );

    // 정적 도우미 전용
    private PackInstalls() {
    }

    /** builder의 Pack 생성과 cacheRoot 아래 설치, 설치 파일 경로 반환 */
    public static Path install(
            Path cacheRoot,
            TestPacks.Builder builder
    ) {

        try {
            Path work = Files
                    .createTempDirectory("doclens-pack");
            PackWriteResult written = builder
                    .writeTo(work);
            PackMeta meta = builder
                    .meta();
            Path target = cacheRoot
                    .resolve("packs")
                    .resolve(meta
                            .packId())
                    .resolve(meta
                            .buildId())
                    .resolve(written
                            .checksum()
                            .substring("sha256:"
                                    .length()) + ".pack");
            Files
                    .createDirectories(target
                            .getParent());

            return Files
                    .move(
                            written
                                    .path(),
                            target
                    );
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /** 설치 파일 경로 기준 이름이 맞는 publication.json 쓰기 */
    public static Path publish(
            Path packFile,
            long publicationSequence
    ) {

        Path buildDirectory = packFile
                .getParent();

        return publish(
                packFile,
                "{\"schemaVersion\":1,\"publicationSequence\":" + publicationSequence
                        + ",\"packId\":\"" + buildDirectory
                                .getParent()
                                .getFileName() + "\""
                        + ",\"buildId\":\"" + buildDirectory
                                .getFileName() + "\""
                        + ",\"checksum\":\"sha256:" + packFile
                                .getFileName()
                                .toString()
                                .replace(
                                        ".pack",
                                        ""
                                ) + "\"}"
        );
    }

    /** 설치 파일과 같은 디렉터리에 주어진 본문의 publication.json 쓰기 */
    public static Path publish(
            Path packFile,
            String json
    ) {

        try {
            return Files
                    .writeString(
                            packFile
                                    .resolveSibling("publication.json"),
                            json
                    );
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
