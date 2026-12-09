package io.github.kangwooju.doclens.mcp.update.store;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.core.pack.support.PackFiles;
import io.github.kangwooju.doclens.mcp.global.cache.CacheDirectory;
import io.github.kangwooju.doclens.mcp.update.exception.PackUpdateException;
import io.github.kangwooju.doclens.mcp.update.type.UpdateFailure;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 캐시 안 설치 파일 조작과 install.lock
 * 쓰기 경로는 심볼릭 링크를 따르지 않고 packs 아래만 허용
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PackInstallStore {

    private static final long LOCK_RETRY_MILLIS = 100;

    private static final String PUBLICATION_FILE = "publication.json";

    private final CacheDirectory cacheDirectory;

    /**
     * 상한 안에서 install.lock 잡기, 잡으면 잠금을 쥔 채널(닫으면 풀림), 못 잡으면 null
     * tryLock의 null과 OverlappingFileLockException 모두 사용 중
     */
    public FileChannel lock(long deadlineNanos) throws IOException, InterruptedException {

        Files
                .createDirectories(cacheDirectory
                        .installLock()
                        .getParent());

        FileChannel channel = FileChannel
                .open(
                        cacheDirectory
                                .installLock(),
                        StandardOpenOption.CREATE,
                        StandardOpenOption.WRITE,
                        LinkOption.NOFOLLOW_LINKS
                );

        try {
            while (true) {
                try {
                    if (channel
                            .tryLock() != null) {
                        return channel;
                    }
                } catch (OverlappingFileLockException exception) {
                    log
                            .info("install lock is held in this process");
                }

                long remaining = deadlineNanos - System
                        .nanoTime();

                if (remaining <= 0) {
                    channel
                            .close();

                    return null;
                }

                Thread
                        .sleep(Math
                                .min(
                                        LOCK_RETRY_MILLIS,
                                        TimeUnit.NANOSECONDS
                                                .toMillis(remaining) + 1
                                ));
            }
        } catch (IOException | InterruptedException | RuntimeException exception) {
            channel
                    .close();

            throw exception;
        }
    }

    /** 지난 실행이 남긴 tmp 아래 파일 삭제 */
    public void clearTemp() {

        Path tmp = cacheDirectory
                .tmp();

        if (!Files
                .isDirectory(
                        tmp,
                        LinkOption.NOFOLLOW_LINKS
                )) {
            return;
        }

        for (Path entry : entries(tmp)) {
            delete(entry);
        }
    }

    /** tmp 아래 비어 있는 새 임시 파일 */
    public Path createTemp() {

        try {
            Path tmp = cacheDirectory
                    .tmp();

            if (Files
                    .isSymbolicLink(tmp)) {
                throw new PackUpdateException(
                        UpdateFailure.PATH_REFUSED,
                        "tmp is a symbolic link: " + tmp
                );
            }

            Files
                    .createDirectories(tmp);

            return Files
                    .createTempFile(
                            tmp,
                            "download-",
                            ".part"
                    );
        } catch (IOException exception) {
            throw new PackUpdateException(
                    UpdateFailure.WRITE_FAILED,
                    "cannot create a temporary file",
                    exception
            );
        }
    }

    /** 임시 파일에 쓰는 스트림 */
    public OutputStream output(Path temp) {

        try {
            return Files
                    .newOutputStream(
                            temp,
                            StandardOpenOption.WRITE,
                            StandardOpenOption.TRUNCATE_EXISTING,
                            LinkOption.NOFOLLOW_LINKS
                    );
        } catch (IOException exception) {
            throw new PackUpdateException(
                    UpdateFailure.WRITE_FAILED,
                    "cannot write " + temp,
                    exception
            );
        }
    }

    /** 링크를 따르지 않은 파일 크기 */
    public long size(Path file) throws IOException {

        return Files
                .readAttributes(
                        file,
                        BasicFileAttributes.class,
                        LinkOption.NOFOLLOW_LINKS
                )
                .size();
    }

    /** 파일 하나 삭제, 링크는 따르지 않고 없으면 무시 */
    public void delete(Path file) {

        try {
            Files
                    .deleteIfExists(file);
        } catch (IOException exception) {
            log
                    .warn(
                            "cannot delete {}: {}",
                            file,
                            exception
                                    .getClass()
                                    .getName()
                    );
        }
    }

    /**
     * 검사만 한 packs/<packId>/<buildId> 경로, 디렉터리를 만들지 않음
     * 정규화한 경로가 packs 바로 아래 두 단계가 아니거나, 있는 단계가 심볼릭 링크 또는 디렉터리가 아니면 PATH_REFUSED
     */
    public Path buildDirectory(
            String packId,
            String buildId
    ) {

        return checkedBuildDirectory(
                packId,
                buildId,
                false
        );
    }

    /** 같은 검사 뒤 없는 단계를 만든 packs/<packId>/<buildId> 디렉터리, 이동 바로 전에만 호출 */
    public Path createBuildDirectory(
            String packId,
            String buildId
    ) {

        return checkedBuildDirectory(
                packId,
                buildId,
                true
        );
    }

    // 경로 검사, create면 없는 단계 만들기
    private Path checkedBuildDirectory(
            String packId,
            String buildId,
            boolean create
    ) {

        Path packs = cacheDirectory
                .packs()
                .toAbsolutePath()
                .normalize();
        Path packDirectory = packs
                .resolve(packId)
                .normalize();
        Path buildDirectory = packDirectory
                .resolve(buildId)
                .normalize();

        if (!packs
                .equals(packDirectory
                        .getParent())
                || !packDirectory
                        .equals(buildDirectory
                                .getParent())) {
            throw refused(buildDirectory);
        }

        try {
            for (Path directory : List
                    .of(
                            packs,
                            packDirectory,
                            buildDirectory
                    )) {
                if (Files
                        .isSymbolicLink(directory)) {
                    throw refused(directory);
                }

                if (!Files
                        .exists(
                                directory,
                                LinkOption.NOFOLLOW_LINKS
                        )) {
                    if (create) {
                        Files
                                .createDirectory(directory);
                    }
                } else if (!Files
                        .isDirectory(
                                directory,
                                LinkOption.NOFOLLOW_LINKS
                        )) {
                    throw refused(directory);
                }
            }
        } catch (IOException exception) {
            throw new PackUpdateException(
                    UpdateFailure.WRITE_FAILED,
                    "cannot create " + buildDirectory,
                    exception
            );
        }

        return buildDirectory;
    }

    /** 링크가 아닌 일반 파일이면 `sha256:` checksum, 아니면 null */
    public String checksum(Path file) {

        if (!Files
                .isRegularFile(
                        file,
                        LinkOption.NOFOLLOW_LINKS
                )) {
            return null;
        }

        try {
            return PackFiles
                    .sha256(file);
        } catch (UncheckedIOException | IllegalStateException exception) {
            return null;
        }
    }

    /** 원자 이동, 같은 이름이 있으면 교체, 원자 이동을 못 하면 실패(일반 이동으로 바꾸지 않음) */
    public void move(
            Path source,
            Path target
    ) throws IOException {

        Files
                .move(
                        source,
                        target,
                        StandardCopyOption.ATOMIC_MOVE
                );
    }

    /** bytes를 tmp 임시 파일로 쓴 뒤 대상으로 원자 이동 */
    public void writeAtomically(
            Path target,
            byte[] bytes
    ) {

        Path temp = createTemp();

        try {
            Files
                    .write(
                            temp,
                            bytes,
                            StandardOpenOption.TRUNCATE_EXISTING,
                            LinkOption.NOFOLLOW_LINKS
                    );
            move(
                    temp,
                    target
            );
        } catch (IOException exception) {
            delete(temp);

            throw new PackUpdateException(
                    UpdateFailure.WRITE_FAILED,
                    "cannot write " + target,
                    exception
            );
        }
    }

    /** 설치된 Build의 publication.json bytes, 링크이거나 없으면 null */
    public byte[] publication(
            String packId,
            String buildId
    ) {

        Path file = cacheDirectory
                .packs()
                .resolve(packId)
                .resolve(buildId)
                .resolve(PUBLICATION_FILE);

        if (!Files
                .isRegularFile(
                        file,
                        LinkOption.NOFOLLOW_LINKS
                )) {
            return null;
        }

        try (InputStream input = Files
                .newInputStream(
                        file,
                        LinkOption.NOFOLLOW_LINKS
                )) {
            return input
                    .readAllBytes();
        } catch (IOException exception) {
            return null;
        }
    }

    /** Build 디렉터리 안 publication.json 경로 */
    public Path publicationFile(Path buildDirectory) {

        return buildDirectory
                .resolve(PUBLICATION_FILE);
    }

    // 디렉터리 항목, 읽기 실패 시 빈 목록
    private static List<Path> entries(Path directory) {

        try (Stream<Path> children = Files
                .list(directory)) {
            return children
                    .toList();
        } catch (IOException exception) {
            return List
                    .of();
        }
    }

    // 캐시 밖이거나 링크인 쓰기 경로 거부
    private static PackUpdateException refused(Path path) {

        return new PackUpdateException(
                UpdateFailure.PATH_REFUSED,
                "refused install path: " + path
        );
    }
}
