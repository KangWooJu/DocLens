package io.github.kangwooju.doclens.mcp.status.facade;

import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.mcp.global.mcp.dto.ServerIdentity;
import io.github.kangwooju.doclens.mcp.pack.dto.ResolvedPack;
import io.github.kangwooju.doclens.mcp.pack.service.InstalledPackService;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore.PackSnapshot;
import io.github.kangwooju.doclens.mcp.status.dto.StatusResult;
import lombok.RequiredArgsConstructor;

/** 서버 상태 조회 Facade */
@Component
@RequiredArgsConstructor
public class StatusFacade {

    private final ServerIdentity serverIdentity;

    private final InstalledPackService installedPackService;

    /** 현재 서버 상태와 설치 build 목록, 스냅숏 참조를 한 번 읽어 만든 응답, 공개 전이면 진행 상태와 빈 목록 */
    public StatusResult status() {

        PackSnapshot snapshot = installedPackService
                .current();

        return StatusResult
                .of(
                        serverIdentity,
                        installedPackService
                                .readiness(snapshot),
                        installedPackService
                                .updateStatus(snapshot),
                        installedPackService
                                .lastAttemptedAt(snapshot),
                        installedPackService
                                .lastConfirmedAt(snapshot),
                        installedPackService
                                .installed(snapshot)
                                .stream()
                                .map(ResolvedPack::from)
                                .toList(),
                        installedPackService
                                .capabilities(snapshot)
                );
    }
}
