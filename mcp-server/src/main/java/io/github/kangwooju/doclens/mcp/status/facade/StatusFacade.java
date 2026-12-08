package io.github.kangwooju.doclens.mcp.status.facade;

import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.core.pack.type.PackCapability;
import io.github.kangwooju.doclens.mcp.global.mcp.dto.ServerIdentity;
import io.github.kangwooju.doclens.mcp.pack.dto.ResolvedPack;
import io.github.kangwooju.doclens.mcp.pack.service.InstalledPackService;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore.PackSnapshot;
import io.github.kangwooju.doclens.mcp.search.dto.SearchStatus;
import io.github.kangwooju.doclens.mcp.search.service.QueryEmbeddingService;
import io.github.kangwooju.doclens.mcp.search.type.SearchMode;
import io.github.kangwooju.doclens.mcp.status.dto.StatusResult;
import lombok.RequiredArgsConstructor;

/** 서버 상태 조회 Facade */
@Component
@RequiredArgsConstructor
public class StatusFacade {

    private final ServerIdentity serverIdentity;

    private final InstalledPackService installedPackService;

    private final QueryEmbeddingService queryEmbeddingService;

    /**
     * 현재 서버 상태와 설치 build 목록, 스냅숏 참조를 한 번 읽어 만든 응답, 공개 전이면 진행 상태와 빈 목록
     * 벡터로 답하는 Pack이 하나라도 있으면 capabilities에 VECTOR 추가
     */
    public StatusResult status() {

        PackSnapshot snapshot = installedPackService
                .current();
        SearchStatus search = queryEmbeddingService
                .status();
        List<String> capabilities = new ArrayList<>(installedPackService
                .capabilities(snapshot));

        if (snapshot != null && search != null && search
                .packs()
                .stream()
                .anyMatch(pack -> !pack
                        .modeEffective()
                        .equals(SearchMode.BM25
                                .wireValue()))) {
            capabilities
                    .add(PackCapability.VECTOR
                            .name());
        }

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
                        capabilities,
                        search
                );
    }
}
