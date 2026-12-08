package io.github.kangwooju.doclens.mcp.status.dto;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

import io.github.kangwooju.doclens.mcp.global.response.type.Readiness;
import io.github.kangwooju.doclens.mcp.global.response.type.UpdateStatus;
import io.github.kangwooju.doclens.mcp.pack.dto.ResolvedPack;
import io.github.kangwooju.doclens.mcp.search.dto.SearchStatus;

/**
 * STATUS 결과 속성, lastAttemptedAt은 대상 중 가장 최근 갱신 시도, lastConfirmedAt은 대상 중 가장 오래된 최신 확인(없으면 null)
 * search는 DOCLENS_SEARCH_MODE가 bm25가 아닐 때만 출력
 */
public record StatusAttributes(
        String programVersion,
        String protocolVersion,
        Readiness readiness,
        UpdateStatus updateStatus,
        String lastAttemptedAt,
        String lastConfirmedAt,
        List<ResolvedPack> installedBuilds,
        List<String> capabilities,
        String errorCode,
        @JsonInclude(JsonInclude.Include.NON_NULL) SearchStatus search
) {

    /** 목록 불변 사본 */
    public StatusAttributes {

        installedBuilds = List
                .copyOf(installedBuilds);
        capabilities = List
                .copyOf(capabilities);
    }
}
