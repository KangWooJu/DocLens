package io.github.kangwooju.doclens.mcp.update.service;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

import org.springframework.stereotype.Service;

import io.github.kangwooju.doclens.mcp.update.dto.ProbeResult;
import io.github.kangwooju.doclens.mcp.update.dto.S3Reply;
import io.github.kangwooju.doclens.mcp.update.exception.PackUpdateException;
import io.github.kangwooju.doclens.mcp.update.handler.S3ManifestHandler;
import io.github.kangwooju.doclens.mcp.update.policy.ManifestPolicy;
import io.github.kangwooju.doclens.mcp.update.type.ProbeOutcome;
import io.github.kangwooju.doclens.mcp.update.type.UpdateFailure;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 불변 publication manifest 순번 탐색
 * 설치된 번호 n을 다시 읽어 로컬 사본과 대조한 뒤 n + 1부터 첫 없음까지 GET
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PackProbeService {

    /** manifest 한 개의 읽기 상한 */
    public static final long MAX_MANIFEST_BYTES = 1024 * 1024;

    private final S3ManifestHandler s3ManifestHandler;

    private final ManifestPolicy manifestPolicy;

    /**
     * 찾은 가장 큰 발행 번호와 그 manifest bytes
     * n의 GET 실패나 bytes 불일치, 그 밖의 오류, 찾은 번호가 없음(m == 0)이면 실패
     */
    public ProbeResult probe(
            String packId,
            long installedSequence,
            byte[] installedManifest,
            long deadlineNanos
    ) {

        manifestPolicy
                .requirePackId(packId);

        long latest = installedSequence;
        byte[] manifest = null;

        if (installedSequence > 0) {
            manifest = fetch(
                    packId,
                    installedSequence,
                    false,
                    deadlineNanos
            );

            if (manifest == null || !Arrays
                    .equals(
                            manifest,
                            installedManifest
                    )) {
                throw new PackUpdateException(
                        UpdateFailure.MANIFEST_CHANGED,
                        packId + " publication " + installedSequence + " differs from the installed copy"
                );
            }
        }

        for (long next = installedSequence + 1;; next++) {
            byte[] found = fetch(
                    packId,
                    next,
                    manifest != null,
                    deadlineNanos
            );

            if (found == null) {
                break;
            }

            latest = next;
            manifest = found;
        }

        if (latest == 0) {
            throw new PackUpdateException(
                    UpdateFailure.NOT_PUBLISHED,
                    packId + " has no readable publication 1, missing and forbidden cannot be told apart"
            );
        }

        log
                .info(
                        "pack {}: installed publication {}, latest {}",
                        packId,
                        installedSequence,
                        latest
                );

        return new ProbeResult(
                latest,
                manifest
        );
    }

    // 번호 하나의 manifest bytes, 없음이면 null, 그 밖의 응답은 S3_ERROR
    private byte[] fetch(
            String packId,
            long publicationSequence,
            boolean succeededBefore,
            long deadlineNanos
    ) {

        String key = manifestPolicy
                .manifestKey(
                        packId,
                        publicationSequence
                );
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        S3Reply reply = s3ManifestHandler
                .get(
                        key,
                        body,
                        MAX_MANIFEST_BYTES,
                        deadlineNanos
                );
        ProbeOutcome outcome = manifestPolicy
                .outcome(
                        reply,
                        succeededBefore
                );

        if (outcome == ProbeOutcome.FOUND) {
            return body
                    .toByteArray();
        }

        if (outcome == ProbeOutcome.ABSENT) {
            return null;
        }

        throw new PackUpdateException(
                UpdateFailure.S3_ERROR,
                key + " answered " + reply
                        .statusCode() + " " + reply
                                .errorCode()
        );
    }
}
