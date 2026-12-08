package io.github.kangwooju.doclens.mcp.update.facade;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.mcp.global.response.type.Readiness;
import io.github.kangwooju.doclens.mcp.global.response.type.UpdateStatus;
import io.github.kangwooju.doclens.mcp.pack.dto.InstalledPack;
import io.github.kangwooju.doclens.mcp.pack.dto.PackUpdateState;
import io.github.kangwooju.doclens.mcp.pack.service.InstalledPackService;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore.PackSnapshot;
import io.github.kangwooju.doclens.mcp.search.service.QueryEmbeddingService;
import io.github.kangwooju.doclens.mcp.update.dto.LockedUpdate;
import io.github.kangwooju.doclens.mcp.update.dto.ProbeResult;
import io.github.kangwooju.doclens.mcp.update.dto.PublicationManifest;
import io.github.kangwooju.doclens.mcp.update.dto.UpdateProperties;
import io.github.kangwooju.doclens.mcp.update.dto.UpdateState;
import io.github.kangwooju.doclens.mcp.update.exception.PackUpdateException;
import io.github.kangwooju.doclens.mcp.update.service.PackInstallService;
import io.github.kangwooju.doclens.mcp.update.service.PackProbeService;
import io.github.kangwooju.doclens.mcp.update.type.UpdateFailure;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 시작 시 Pack 갱신 Facade
 * 잠금, 임시 파일 정리, 로컬 훑기, S3 순번 탐색, 필요한 설치와 다시 훑기, 상태 기록, 잠금 풀기, 검색 모델 적재, 스냅숏 한 번 공개 순서
 * 전체 상한(잠금 대기 포함) 안에서 실행, 실패해도 스냅숏은 공개
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PackUpdateFacade {

    private final InstalledPackService installedPackService;

    private final PackProbeService packProbeService;

    private final PackInstallService packInstallService;

    private final UpdateProperties updateProperties;

    private final QueryEmbeddingService queryEmbeddingService;

    /** 갱신 한 번과 스냅숏 공개, 갱신이 꺼졌거나 잠금을 못 잡으면 로컬 훑기 결과만 공개 */
    public void update() {

        long deadlineNanos = System
                .nanoTime() + updateProperties
                        .update()
                        .timeout()
                        .toNanos();
        Instant attemptedAt = Instant
                .now();
        Map<String, PackUpdateState> previous = packInstallService
                .readState()
                .packs();

        installedPackService
                .progress(
                        Readiness.CHECKING,
                        previous
                );

        if (!updateProperties
                .s3()
                .enabled()) {
            publishLocal(
                    previous,
                    null,
                    null
            );
            return;
        }

        FileChannel lock;

        try {
            lock = packInstallService
                    .lock(deadlineNanos);
        } catch (InterruptedException exception) {
            Thread
                    .currentThread()
                    .interrupt();
            log
                    .warn("pack update cancelled while waiting for the install lock");
            return;
        } catch (IOException exception) {
            log
                    .error(
                            "cannot open install.lock, update failed: {}: {}",
                            exception
                                    .getClass()
                                    .getName(),
                            exception
                                    .getMessage()
                    );
            publishLocal(
                    previous,
                    attemptedAt,
                    UpdateFailure.LOCK_FAILED
            );
            return;
        }

        if (lock == null) {
            log
                    .warn("install lock is busy past the update deadline, using installed packs");
            publishLocal(
                    previous,
                    attemptedAt,
                    null
            );
            return;
        }

        LockedUpdate locked = null;

        try (FileChannel held = lock) {
            locked = updateLocked(
                    attemptedAt,
                    deadlineNanos
            );
        } catch (IOException exception) {
            log
                    .warn(
                            "cannot release the install lock: {}",
                            exception
                                    .getClass()
                                    .getName()
                    );
        }

        if (locked != null) {
            prepareAndPublish(
                    locked
                            .snapshot(),
                    locked
                            .results()
            );
        }
    }

    // 잠금 안에서 정리, 기록 다시 읽기, 훑기, 탐색, 설치, 다시 훑기, 상태 기록, 공개할 스냅숏과 결과 반환
    // 스냅숏은 잠금 안에서 열었으므로 잠금을 푼 뒤 다른 세션이 정리해도 열린 파일로 읽음
    private LockedUpdate updateLocked(
            Instant attemptedAt,
            long deadlineNanos
    ) {

        packInstallService
                .clearTemp();

        // 잠금을 기다리는 사이 다른 프로세스가 쓴 기록을 합치기의 바탕으로
        Map<String, PackUpdateState> stored = packInstallService
                .readState()
                .packs();

        PackSnapshot snapshot = scan();
        List<InstalledPack> installed = snapshot
                .installed();
        List<String> targets = targets(installed);
        Map<String, Long> latest = new HashMap<>();
        Map<String, PublicationManifest> pending = new LinkedHashMap<>();
        Map<String, UpdateFailure> failures = new HashMap<>();

        if (targets
                .isEmpty()) {
            log
                    .warn("no pack to update: set DOCLENS_PACKS (for example spring-boot-4.1.2)");
        }

        for (String packId : targets) {
            try {
                InstalledPack newest = newest(
                        installed,
                        packId
                );
                long installedSequence = newest == null
                        ? 0
                        : newest
                                .publicationSequence();
                ProbeResult probe = packProbeService
                        .probe(
                                packId,
                                installedSequence,
                                newest == null
                                        ? null
                                        : packInstallService
                                                .installedManifest(
                                                        packId,
                                                        newest
                                                                .buildId()
                                                ),
                                deadlineNanos
                        );

                latest
                        .put(
                                packId,
                                probe
                                        .latestSequence()
                        );

                if (probe
                        .latestSequence() > installedSequence) {
                    pending
                            .put(
                                    packId,
                                    packInstallService
                                            .manifest(
                                                    packId,
                                                    probe
                                            )
                            );
                }
            } catch (RuntimeException exception) {
                failures
                        .put(
                                packId,
                                failure(
                                        packId,
                                        exception
                                )
                        );
            }
        }

        if (!pending
                .isEmpty()) {
            snapshot
                    .close();

            for (PublicationManifest manifest : pending
                    .values()) {
                try {
                    install(
                            manifest,
                            deadlineNanos
                    );
                } catch (RuntimeException exception) {
                    failures
                            .put(
                                    manifest
                                            .packId(),
                                    failure(
                                            manifest
                                                    .packId(),
                                            exception
                                    )
                            );
                }
            }

            snapshot = scan();
        }

        Map<String, PackUpdateState> results = new LinkedHashMap<>();

        for (String packId : targets) {
            InstalledPack selected = newest(
                    snapshot
                            .installed(),
                    packId
            );
            UpdateFailure failure = failures
                    .get(packId);

            if (failure == null && (selected == null || !Objects
                    .equals(
                            selected
                                    .publicationSequence(),
                            latest
                                    .get(packId)
                    ))) {
                failure = UpdateFailure.NOT_SELECTED;
            }

            results
                    .put(
                            packId,
                            failure == null
                                    ? new PackUpdateState(
                                            UpdateStatus.CURRENT,
                                            attemptedAt,
                                            attemptedAt,
                                            null
                                    )
                                    : new PackUpdateState(
                                            UpdateStatus.UPDATE_FAILED,
                                            attemptedAt,
                                            lastConfirmedAt(
                                                    stored,
                                                    packId
                                            ),
                                            failure
                                                    .name()
                                    )
                    );
        }

        writeState(
                stored,
                results
        );

        return new LockedUpdate(
                snapshot,
                results
        );
    }

    // 내려받기와 검증이 필요하면 하고 publication.json 쓰기
    private void install(
            PublicationManifest manifest,
            long deadlineNanos
    ) {

        if (!packInstallService
                .installed(manifest)) {
            installedPackService
                    .progress(Readiness.DOWNLOADING);
            Path temp = packInstallService
                    .download(
                            manifest,
                            deadlineNanos
                    );
            installedPackService
                    .progress(Readiness.VERIFYING);
            packInstallService
                    .verifyAndMove(
                            manifest,
                            temp
                    );
        }

        packInstallService
                .writePublication(manifest);
        log
                .info(
                        "installed {} publication {} ({})",
                        manifest
                                .packId(),
                        manifest
                                .publicationSequence(),
                        manifest
                                .buildId()
                );
    }

    // 갱신 없이 로컬 훑기 공개, 실패 사유가 있으면 UPDATE_FAILED, 없으면 Pack이 있을 때 STALE_SOURCE, 없을 때 FIRST_INSTALL_PENDING
    private void publishLocal(
            Map<String, PackUpdateState> previous,
            Instant attemptedAt,
            UpdateFailure failure
    ) {

        PackSnapshot snapshot = scan();
        Map<String, PackUpdateState> results = new LinkedHashMap<>();

        for (String packId : targets(snapshot
                .installed())) {
            PackUpdateState before = previous
                    .get(packId);
            boolean hasPack = snapshot
                    .installed()
                    .stream()
                    .anyMatch(pack -> pack
                            .packId()
                            .equals(packId));

            results
                    .put(
                            packId,
                            new PackUpdateState(
                                    failure != null
                                            ? UpdateStatus.UPDATE_FAILED
                                            : hasPack
                                                    ? UpdateStatus.STALE_SOURCE
                                                    : UpdateStatus.FIRST_INSTALL_PENDING,
                                    attemptedAt != null || before == null
                                            ? attemptedAt
                                            : before
                                                    .lastAttemptedAt(),
                                    before == null
                                            ? null
                                            : before
                                                    .lastConfirmedAt(),
                                    failure == null
                                            ? null
                                            : failure
                                                    .name()
                            )
                    );
        }

        prepareAndPublish(
                snapshot,
                results
        );
    }

    // 검색 모델과 벡터 적재 뒤 스냅숏 공개, 적재 실패는 기록만 하고 BM25로 공개
    private void prepareAndPublish(
            PackSnapshot snapshot,
            Map<String, PackUpdateState> results
    ) {

        try {
            queryEmbeddingService
                    .prepare(snapshot);
        } catch (Exception | LinkageError exception) {
            log
                    .error(
                            "search preparation failed, publishing with bm25",
                            exception
                    );
        }

        installedPackService
                .publish(
                        snapshot,
                        results
                );
    }

    // 로컬 훑기, 실패하면 빈 스냅숏
    private PackSnapshot scan() {

        try {
            return installedPackService
                    .scan();
        } catch (RuntimeException exception) {
            log
                    .error(
                            "pack scan failed, publishing an empty snapshot",
                            exception
                    );

            return PackSnapshot
                    .empty();
        }
    }

    // DOCLENS_PACKS, 없으면 설치된 packId들
    private List<String> targets(List<InstalledPack> installed) {

        List<String> configured = updateProperties
                .packs();

        if (!configured
                .isEmpty()) {
            return configured
                    .stream()
                    .distinct()
                    .toList();
        }

        return installed
                .stream()
                .map(InstalledPack::packId)
                .distinct()
                .sorted()
                .toList();
    }

    // packId의 publication.json 있는 Build 중 번호가 가장 큰 것, 없으면 null
    private static InstalledPack newest(
            List<InstalledPack> installed,
            String packId
    ) {

        return installed
                .stream()
                .filter(pack -> pack
                        .packId()
                        .equals(packId))
                .filter(pack -> pack
                        .publicationSequence() != null)
                .max(Comparator
                        .comparing(InstalledPack::publicationSequence))
                .orElse(null);
    }

    // 실패 사유 기록과 반환
    private static UpdateFailure failure(
            String packId,
            RuntimeException exception
    ) {

        if (exception instanceof PackUpdateException update) {
            Throwable cause = update
                    .getCause();

            log
                    .warn(
                            "pack {} update failed: {}{}",
                            packId,
                            update
                                    .getMessage(),
                            cause == null
                                    ? ""
                                    : " (cause " + cause
                                            .getClass()
                                            .getName() + ": " + cause
                                                    .getMessage() + ")"
                    );

            return update
                    .reason();
        }

        log
                .error(
                        "pack {} update failed unexpectedly",
                        packId,
                        exception
                );

        return UpdateFailure.UNEXPECTED;
    }

    // 지난 기록의 최신 확인 시각
    private static Instant lastConfirmedAt(
            Map<String, PackUpdateState> previous,
            String packId
    ) {

        PackUpdateState before = previous
                .get(packId);

        return before == null
                ? null
                : before
                        .lastConfirmedAt();
    }

    // 지난 기록에 이번 결과를 덮어 쓴 update-state.json, 실패는 기록만
    private void writeState(
            Map<String, PackUpdateState> previous,
            Map<String, PackUpdateState> results
    ) {

        Map<String, PackUpdateState> merged = new HashMap<>(previous);
        merged
                .putAll(results);

        try {
            packInstallService
                    .writeState(new UpdateState(merged));
        } catch (RuntimeException exception) {
            log
                    .warn(
                            "cannot write the update state: {}",
                            exception
                                    .getClass()
                                    .getName()
                    );
        }
    }
}
