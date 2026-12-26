package io.github.kangwooju.doclens.mcp.pack.service;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.stereotype.Service;

import io.github.kangwooju.doclens.core.pack.type.PackCapability;
import io.github.kangwooju.doclens.mcp.global.response.exception.ToolFailureException;
import io.github.kangwooju.doclens.mcp.global.response.type.Readiness;
import io.github.kangwooju.doclens.mcp.global.response.type.ToolErrorCode;
import io.github.kangwooju.doclens.mcp.global.response.type.UpdateStatus;
import io.github.kangwooju.doclens.mcp.pack.dto.InstalledPack;
import io.github.kangwooju.doclens.mcp.pack.dto.PackUpdateState;
import io.github.kangwooju.doclens.mcp.pack.policy.VersionOrderPolicy;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore.PackSnapshot;
import lombok.RequiredArgsConstructor;

/**
 * 설치 Pack 스냅숏 공개와 조회, 준비 상태 판정
 * 공개 전 조회는 공개를 기다리고 상한을 넘으면 NOT_READY, 갱신 대상 packId별 결과를 합쳐 READY, READY_STALE, NOT_READY
 */
@Service
@RequiredArgsConstructor
public class InstalledPackService implements AutoCloseable {

    /** 제공하는 검색 방식 */
    public static final List<String> SERVED_CAPABILITIES = List
            .of(PackCapability.BM25
                    .name());

    /** 공개 전 조회가 기다리는 상한, MCP 클라이언트의 흔한 요청 제한 60초보다 짧게 둔 값 */
    public static final Duration DEFAULT_READY_WAIT = Duration
            .ofSeconds(30);

    private final InstalledPackStore installedPackStore;

    private final VersionOrderPolicy versionOrderPolicy;

    // 공개, 준비 실패, 닫기 중 먼저 온 것에 열리는 문
    private final CountDownLatch settled = new CountDownLatch(1);

    // 닫은 뒤의 빈 표시 스냅숏, 공개를 막고 NOT_READY로 응답
    private static final PackSnapshot CLOSED = PackSnapshot
            .empty();

    // 갱신 상태 심각도 순서(앞이 나쁨)
    private static final List<UpdateStatus> SEVERITY = List
            .of(
                    UpdateStatus.UPDATE_FAILED,
                    UpdateStatus.FIRST_INSTALL_PENDING,
                    UpdateStatus.STALE_SOURCE,
                    UpdateStatus.CURRENT
            );

    private final AtomicReference<PackSnapshot> published = new AtomicReference<>();

    // 공개 전 진행 상태
    private final AtomicReference<Readiness> progress = new AtomicReference<>(Readiness.STARTING);

    // 시작 때 읽은 지난 갱신 기록, 공개 전 응답용
    private final AtomicReference<Map<String, PackUpdateState>> previous = new AtomicReference<>(Map
            .of());

    // 공개와 함께 정한 갱신 대상별 결과, null이면 대상 없이 스냅숏만으로 판정
    private final AtomicReference<Map<String, PackUpdateState>> targets = new AtomicReference<>();

    /** 공개하지 않은 새 스냅숏, 공개 전까지 호출자가 닫기 책임 */
    public PackSnapshot scan() {

        return installedPackStore
                .scan();
    }

    /** 공개 전 진행 상태 바꾸기 */
    public void progress(Readiness readiness) {

        progress
                .set(readiness);
    }

    /** 공개 전 진행 상태와 지난 갱신 기록 */
    public void progress(
            Readiness readiness,
            Map<String, PackUpdateState> previousStates
    ) {

        previous
                .set(Map
                        .copyOf(previousStates));
        progress
                .set(readiness);
    }

    /** 갱신 대상 없이 스냅숏 공개, Pack이 있으면 READY_STALE, 없으면 NOT_READY */
    public void publish(PackSnapshot snapshot) {

        publish(
                snapshot,
                null
        );
    }

    /**
     * 스냅숏과 갱신 대상별 결과 공개, 한 번만 허용
     * 받은 스냅숏 소유권은 이 서비스로 넘어오고 거절 시 닫기
     */
    public synchronized void publish(
            PackSnapshot snapshot,
            Map<String, PackUpdateState> results
    ) {

        if (published
                .get() == null) {
            targets
                    .set(results == null
                            ? null
                            : Map
                                    .copyOf(results));
        }

        if (!published
                .compareAndSet(
                        null,
                        snapshot
                )) {
            snapshot
                    .close();

            throw new IllegalStateException(published
                    .get() == CLOSED
                            ? "pack service is closed"
                            : "pack snapshot is already published");
        }

        settled
                .countDown();
    }

    /** 스냅숏 공개 여부 */
    public boolean published() {

        return current() != null;
    }

    /** 지금 공개된 스냅숏, 공개 전이면 null */
    public PackSnapshot current() {

        return published
                .get();
    }

    /** 공개 전 조회가 기다리는 상한 */
    protected Duration readyWait() {

        return DEFAULT_READY_WAIT;
    }

    /** 스냅숏을 공개하지 못한 채 준비가 끝남, 기다리는 조회를 바로 NOT_READY로 끝냄 */
    public void abandon() {

        progress(Readiness.NOT_READY);
        settled
                .countDown();
    }

    /** 공개한 스냅숏, 공개 전이면 상한까지 기다리고 그래도 없으면 NOT_READY */
    public PackSnapshot snapshot() {

        awaitSettled();

        PackSnapshot snapshot = current();

        if (snapshot == null) {
            throw new ToolFailureException(ToolErrorCode.NOT_READY);
        }

        return snapshot;
    }

    /** 설치 Pack 전체(프로젝트, 버전, buildId 순), 공개 전이면 NOT_READY */
    public List<InstalledPack> installed() {

        return installed(snapshot());
    }

    /** 주어진 스냅숏의 설치 Pack 전체(프로젝트, 버전, buildId 순), null이면 빈 목록 */
    public List<InstalledPack> installed(PackSnapshot snapshot) {

        if (snapshot == null) {
            return List
                    .of();
        }

        return snapshot
                .installed()
                .stream()
                .sorted(Comparator
                        .comparing(InstalledPack::project)
                        .thenComparing(
                                InstalledPack::exactVersion,
                                versionOrderPolicy
                        )
                        .thenComparing(InstalledPack::buildId))
                .toList();
    }

    /** 한 프로젝트의 설치 Pack(버전 순서, buildId 순) */
    public List<InstalledPack> versions(String project) {

        return installed()
                .stream()
                .filter(pack -> pack
                        .project()
                        .equals(project))
                .toList();
    }

    /** 프로젝트와 버전으로 고른 Pack, build가 여럿이면 발행 번호가 큰 쪽, 번호가 없으면 가장 최근 설치 */
    public Optional<InstalledPack> resolve(
            String project,
            String exactVersion,
            String buildId
    ) {

        return snapshot()
                .installed()
                .stream()
                .filter(pack -> pack
                        .project()
                        .equals(project))
                .filter(pack -> pack
                        .exactVersion()
                        .equals(exactVersion))
                .filter(pack -> buildId == null || pack
                        .buildId()
                        .equals(buildId))
                .max(Comparator
                        .comparing(
                                InstalledPack::publicationSequence,
                                Comparator
                                        .nullsFirst(Comparator
                                                .naturalOrder())
                        )
                        .thenComparing(InstalledPack::installedAt)
                        .thenComparing(InstalledPack::buildId));
    }

    /** 이 서버가 설치 Pack으로 제공하는 검색 능력 */
    public List<String> capabilities() {

        return capabilities(snapshot());
    }

    /** 주어진 스냅숏 기준 검색 능력, null이면 빈 목록 */
    public List<String> capabilities(PackSnapshot snapshot) {

        if (snapshot == null) {
            return List
                    .of();
        }

        List<InstalledPack> installed = snapshot
                .installed();

        return SERVED_CAPABILITIES
                .stream()
                .filter(capability -> installed
                        .stream()
                        .anyMatch(pack -> pack
                                .capabilities()
                                .contains(capability)))
                .toList();
    }

    /** 검색 준비 상태, 공개 전이면 진행 상태 */
    public Readiness readiness() {

        return readiness(current());
    }

    /**
     * 주어진 스냅숏 기준 준비 상태, null(공개 전)이면 진행 상태
     * 대상이 모두 CURRENT이고 Pack이 있으면 READY, 유효 Pack이 있는 대상이 없으면 NOT_READY, 그 밖은 READY_STALE
     */
    public Readiness readiness(PackSnapshot snapshot) {

        if (snapshot == null) {
            return progress
                    .get();
        }

        Map<String, PackUpdateState> results = results(snapshot);

        if (results == null) {
            return snapshot
                    .installed()
                    .isEmpty()
                    ? Readiness.NOT_READY
                    : Readiness.READY_STALE;
        }

        List<String> withPack = results
                .keySet()
                .stream()
                .filter(packId -> snapshot
                        .installed()
                        .stream()
                        .anyMatch(pack -> pack
                                .packId()
                                .equals(packId)))
                .toList();

        if (withPack
                .isEmpty()) {
            return Readiness.NOT_READY;
        }

        boolean allCurrent = withPack
                .size() == results
                        .size()
                && results
                        .values()
                        .stream()
                        .allMatch(state -> state
                                .updateStatus() == UpdateStatus.CURRENT);

        return allCurrent
                ? Readiness.READY
                : Readiness.READY_STALE;
    }

    /** 갱신 상태, 공개 전이면 지난 기록 */
    public UpdateStatus updateStatus() {

        return updateStatus(current());
    }

    /** 주어진 스냅숏 기준 갱신 상태, 대상 중 가장 나쁜 값, null(공개 전)이면 지난 기록의 값(없으면 null) */
    public UpdateStatus updateStatus(PackSnapshot snapshot) {

        if (snapshot == null) {
            return worst(previous
                    .get());
        }

        Map<String, PackUpdateState> results = results(snapshot);

        if (results == null) {
            return snapshot
                    .installed()
                    .isEmpty()
                    ? UpdateStatus.FIRST_INSTALL_PENDING
                    : UpdateStatus.STALE_SOURCE;
        }

        UpdateStatus worst = worst(results);

        return worst == null
                ? UpdateStatus.FIRST_INSTALL_PENDING
                : worst;
    }

    /** 대상 중 가장 최근 시도 시각, 공개 전이면 지난 기록 기준, 없으면 null */
    public Instant lastAttemptedAt(PackSnapshot snapshot) {

        return states(snapshot)
                .values()
                .stream()
                .map(PackUpdateState::lastAttemptedAt)
                .filter(Objects::nonNull)
                .max(Comparator
                        .naturalOrder())
                .orElse(null);
    }

    /** 대상 중 가장 오래된 최신 확인 시각, 확인 기록이 없는 대상이 있으면 null */
    public Instant lastConfirmedAt(PackSnapshot snapshot) {

        Map<String, PackUpdateState> states = states(snapshot);

        if (states
                .isEmpty() || states
                        .values()
                        .stream()
                        .anyMatch(state -> state
                                .lastConfirmedAt() == null)) {
            return null;
        }

        return states
                .values()
                .stream()
                .map(PackUpdateState::lastConfirmedAt)
                .min(Comparator
                        .naturalOrder())
                .orElse(null);
    }

    /** packId 하나의 최신 확인 시각, 기록이 없으면 null */
    public Instant lastConfirmedAt(String packId) {

        PackUpdateState state = states(current())
                .get(packId);

        return state == null
                ? null
                : state
                        .lastConfirmedAt();
    }

    // 공개 뒤 대상별 결과, 닫힘 표시나 대상 없는 공개면 null
    private Map<String, PackUpdateState> results(PackSnapshot snapshot) {

        return snapshot == CLOSED
                ? null
                : targets
                        .get();
    }

    // 공개 전이면 지난 기록, 뒤면 대상별 결과(없으면 빈 지도)
    private Map<String, PackUpdateState> states(PackSnapshot snapshot) {

        if (snapshot == null) {
            return previous
                    .get();
        }

        Map<String, PackUpdateState> results = results(snapshot);

        return results == null
                ? Map
                        .of()
                : results;
    }

    // 상태 중 가장 나쁜 값, 비어 있으면 null
    private static UpdateStatus worst(Map<String, PackUpdateState> states) {

        return states
                .values()
                .stream()
                .map(PackUpdateState::updateStatus)
                .filter(Objects::nonNull)
                .min(Comparator
                        .comparingInt(SEVERITY::indexOf))
                .orElse(null);
    }

    // 공개나 준비 실패까지 상한 안에서 대기, 중단되면 중단 표시만 되돌림
    private void awaitSettled() {

        try {
            settled
                    .await(
                            readyWait()
                                    .toMillis(),
                            TimeUnit.MILLISECONDS
                    );
        } catch (InterruptedException exception) {
            Thread
                    .currentThread()
                    .interrupt();
        }
    }

    /** 빈 표시 스냅숏으로 바꿔 새 조회와 공개를 막은 뒤 공개한 스냅숏의 Reader 닫기 */
    @Override
    public void close() {

        PackSnapshot snapshot = published
                .getAndSet(CLOSED);

        settled
                .countDown();

        if (snapshot != null) {
            snapshot
                    .close();
        }
    }
}
