package io.github.kangwooju.doclens.mcp.update.service;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import org.springframework.stereotype.Service;

import io.github.kangwooju.doclens.core.pack.dto.PackInfo;
import io.github.kangwooju.doclens.core.pack.exception.PackValidationException;
import io.github.kangwooju.doclens.core.pack.reader.PackReader;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore;
import io.github.kangwooju.doclens.mcp.update.dto.ProbeResult;
import io.github.kangwooju.doclens.mcp.update.dto.PublicationManifest;
import io.github.kangwooju.doclens.mcp.update.dto.S3Reply;
import io.github.kangwooju.doclens.mcp.update.dto.UpdateState;
import io.github.kangwooju.doclens.mcp.update.exception.PackUpdateException;
import io.github.kangwooju.doclens.mcp.update.handler.PackSourceHandler;
import io.github.kangwooju.doclens.mcp.update.policy.ManifestPolicy;
import io.github.kangwooju.doclens.mcp.update.store.PackInstallStore;
import io.github.kangwooju.doclens.mcp.update.store.UpdateStateStore;
import io.github.kangwooju.doclens.mcp.update.type.UpdateFailure;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Pack 설치, 잠금, 임시 파일 정리, update-state.json
 * 임시 파일로 받아 크기, sha256, PackReader 검증 뒤 원자 이동과 검증 기록, 마지막에 publication.json
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PackInstallService {

    private final PackSourceHandler packSourceHandler;

    private final ManifestPolicy manifestPolicy;

    private final PackInstallStore packInstallStore;

    private final UpdateStateStore updateStateStore;

    private final InstalledPackStore installedPackStore;

    /** 상한 안에서 install.lock 잡기, 못 잡으면 null */
    public FileChannel lock(long deadlineNanos) throws IOException, InterruptedException {

        return packInstallStore
                .lock(deadlineNanos);
    }

    /** 지난 실행이 남긴 임시 파일 삭제 */
    public void clearTemp() {

        packInstallStore
                .clearTemp();
    }

    /** 지난 갱신 기록 */
    public UpdateState readState() {

        return updateStateStore
                .read();
    }

    /** 갱신 기록 원자 쓰기 */
    public void writeState(UpdateState state) {

        updateStateStore
                .write(state);
    }

    /** 설치된 Build의 publication.json bytes, 없으면 null */
    public byte[] installedManifest(
            String packId,
            String buildId
    ) {

        return packInstallStore
                .publication(
                        packId,
                        buildId
                );
    }

    /** 탐색으로 찾은 manifest 검증 */
    public PublicationManifest manifest(
            String packId,
            ProbeResult probe
    ) {

        return manifestPolicy
                .manifest(
                        probe
                                .manifest(),
                        packId,
                        probe
                                .latestSequence()
                );
    }

    /** 대상 .pack이 이미 있고 sha256이 같은지 */
    public boolean installed(PublicationManifest manifest) {

        return manifest
                .checksum()
                .equals(packInstallStore
                        .checksum(packFile(manifest)));
    }

    /** 임시 파일로 받으며 크기와 sha256 대조, 실패 시 임시 파일 삭제 */
    public Path download(
            PublicationManifest manifest,
            long deadlineNanos
    ) {

        Path temp = packInstallStore
                .createTemp();
        boolean kept = false;

        try {
            MessageDigest digest = MessageDigest
                    .getInstance("SHA-256");
            S3Reply reply;

            try (OutputStream file = new DigestOutputStream(
                    packInstallStore
                            .output(temp),
                    digest
            )) {
                reply = packSourceHandler
                        .get(
                                manifest
                                        .objectKey(),
                                file,
                                manifest
                                        .sizeBytes(),
                                deadlineNanos
                        );
            }

            if (reply
                    .statusCode() != 200) {
                throw new PackUpdateException(
                        UpdateFailure.S3_ERROR,
                        manifest
                                .objectKey() + " answered " + reply
                                        .statusCode() + " " + reply
                                                .errorCode()
                );
            }

            long written = packInstallStore
                    .size(temp);

            if (written != manifest
                    .sizeBytes()) {
                throw new PackUpdateException(
                        UpdateFailure.SIZE_MISMATCH,
                        manifest
                                .objectKey() + " has " + written + " bytes, manifest says " + manifest
                                        .sizeBytes()
                );
            }

            String checksum = "sha256:" + HexFormat
                    .of()
                    .formatHex(digest
                            .digest());

            if (!checksum
                    .equals(manifest
                            .checksum())) {
                throw new PackUpdateException(
                        UpdateFailure.CHECKSUM_MISMATCH,
                        manifest
                                .objectKey() + " checksum " + checksum
                );
            }

            kept = true;

            return temp;
        } catch (IOException exception) {
            throw new PackUpdateException(
                    UpdateFailure.WRITE_FAILED,
                    "cannot write " + temp,
                    exception
            );
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        } finally {
            if (!kept) {
                packInstallStore
                        .delete(temp);
            }
        }
    }

    /** 임시 파일을 PackReader로 검증하고 Reader를 닫은 뒤 설치 위치로 원자 이동과 검증 기록, 실패 시 임시 파일 삭제 */
    public void verifyAndMove(
            PublicationManifest manifest,
            Path temp
    ) {

        try {
            try (PackReader reader = PackReader
                    .open(temp)) {
                PackInfo info = reader
                        .info();

                if (!info
                        .packId()
                        .equals(manifest
                                .packId())
                        || !info
                                .buildId()
                                .equals(manifest
                                        .buildId())) {
                    throw new PackUpdateException(
                            UpdateFailure.PACK_INVALID,
                            "pack identity differs from the manifest: " + info
                                    .packId() + "/" + info
                                            .buildId()
                    );
                }
            } catch (PackValidationException exception) {
                throw new PackUpdateException(
                        UpdateFailure.PACK_INVALID,
                        exception
                                .reason()
                                .name(),
                        exception
                );
            }

            packInstallStore
                    .createBuildDirectory(
                            manifest
                                    .packId(),
                            manifest
                                    .buildId()
                    );
            packInstallStore
                    .move(
                            temp,
                            packFile(manifest)
                    );
            // download()에서 manifest checksum과 대조한 파일
            installedPackStore
                    .writeRecord(
                            packFile(manifest),
                            manifest
                                    .checksum()
                    );
        } catch (IOException exception) {
            throw new PackUpdateException(
                    UpdateFailure.MOVE_FAILED,
                    "cannot move the pack into place, atomic move only",
                    exception
            );
        } finally {
            packInstallStore
                    .delete(temp);
        }
    }

    /** manifest 사본을 Build 디렉터리의 publication.json으로 원자 쓰기, 설치 완료 표시 */
    public void writePublication(PublicationManifest manifest) {

        packInstallStore
                .writeAtomically(
                        packInstallStore
                                .publicationFile(packInstallStore
                                        .createBuildDirectory(
                                                manifest
                                                        .packId(),
                                                manifest
                                                        .buildId()
                                        )),
                        manifest
                                .bytes()
                );
    }

    // 검사한 경로의 packs/<packId>/<buildId>/<hex>.pack, 디렉터리는 만들지 않음
    private Path packFile(PublicationManifest manifest) {

        return packInstallStore
                .buildDirectory(
                        manifest
                                .packId(),
                        manifest
                                .buildId()
                )
                .resolve(manifest
                        .hex() + ".pack");
    }
}
