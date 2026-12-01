package io.github.kangwooju.doclens.mcp.pack.service;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.stereotype.Service;

import io.github.kangwooju.doclens.core.pack.type.PackCapability;
import io.github.kangwooju.doclens.mcp.global.response.exception.ToolFailureException;
import io.github.kangwooju.doclens.mcp.global.response.type.Readiness;
import io.github.kangwooju.doclens.mcp.global.response.type.ToolErrorCode;
import io.github.kangwooju.doclens.mcp.global.response.type.UpdateStatus;
import io.github.kangwooju.doclens.mcp.pack.dto.InstalledPack;
import io.github.kangwooju.doclens.mcp.pack.policy.VersionOrderPolicy;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore.PackSnapshot;
import lombok.RequiredArgsConstructor;

/**
 * 설치 Pack 스냅숏 공개와 조회, 준비 상태 판정
 * 공개 전 조회는 NOT_READY, 서버 최신 확인 전이라 Pack이 있으면 READY_STALE
 */
@Service
@RequiredArgsConstructor
public class InstalledPackService implements AutoCloseable {

    /** 제공하는 검색 방식 */
    public static final List<String> SERVED_CAPABILITIES = List
            .of(PackCapability.BM25
                    .name());

    private final InstalledPackStore installedPackStore;

    private final VersionOrderPolicy versionOrderPolicy;

    // 닫은 뒤의 빈 표시 스냅숏, 공개를 막고 NOT_READY로 응답
    private static final PackSnapshot CLOSED = PackSnapshot
            .empty();

    private final AtomicReference<PackSnapshot> published = new AtomicReference<>();

    /** 공개하지 않은 새 스냅숏, 공개 전까지 호출자가 닫기 책임 */
    public PackSnapshot scan() {

        return installedPackStore
                .scan();
    }

    /** 스냅숏 공개, 한 번만 허용, 받은 스냅숏 소유권은 이 서비스로 넘어오고 거절 시 닫기 */
    public void publish(PackSnapshot snapshot) {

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

    /** 공개한 스냅숏, 공개 전이면 NOT_READY */
    public PackSnapshot snapshot() {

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

    /** 검색 준비 상태, 공개 전이면 STARTING */
    public Readiness readiness() {

        return readiness(current());
    }

    /** 주어진 스냅숏 기준 준비 상태, null(공개 전)이면 STARTING */
    public Readiness readiness(PackSnapshot snapshot) {

        if (snapshot == null) {
            return Readiness.STARTING;
        }

        return snapshot
                .installed()
                .isEmpty()
                ? Readiness.NOT_READY
                : Readiness.READY_STALE;
    }

    /** 갱신 상태, 공개 전이면 이전 기록이 없어 null */
    public UpdateStatus updateStatus() {

        return updateStatus(current());
    }

    /** 주어진 스냅숏 기준 갱신 상태, null(공개 전)이면 null */
    public UpdateStatus updateStatus(PackSnapshot snapshot) {

        if (snapshot == null) {
            return null;
        }

        return snapshot
                .installed()
                .isEmpty()
                ? UpdateStatus.FIRST_INSTALL_PENDING
                : UpdateStatus.STALE_SOURCE;
    }

    /** 빈 표시 스냅숏으로 바꿔 새 조회와 공개를 막은 뒤 공개한 스냅숏의 Reader 닫기 */
    @Override
    public void close() {

        PackSnapshot snapshot = published
                .getAndSet(CLOSED);

        if (snapshot != null) {
            snapshot
                    .close();
        }
    }
}
