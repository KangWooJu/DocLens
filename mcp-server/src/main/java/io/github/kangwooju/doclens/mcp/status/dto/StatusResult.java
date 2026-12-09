package io.github.kangwooju.doclens.mcp.status.dto;

import java.time.Instant;
import java.util.List;

import io.github.kangwooju.doclens.mcp.global.mcp.dto.ServerIdentity;
import io.github.kangwooju.doclens.mcp.global.response.type.Readiness;
import io.github.kangwooju.doclens.mcp.global.response.type.UpdateStatus;
import io.github.kangwooju.doclens.mcp.pack.dto.ResolvedPack;
import io.github.kangwooju.doclens.mcp.search.dto.SearchStatus;

/** get_status 결과, text와 citation은 null */
public record StatusResult(
        String kind,
        String id,
        String text,
        Object citation,
        StatusAttributes attributes
) {

    /** 서버 정보와 설치 Pack 기준 상태, search는 BM25 요청이면 null */
    public static StatusResult of(
            ServerIdentity identity,
            Readiness readiness,
            UpdateStatus updateStatus,
            Instant lastAttemptedAt,
            Instant lastConfirmedAt,
            List<ResolvedPack> installedBuilds,
            List<String> capabilities,
            SearchStatus search
    ) {

        return new StatusResult(
                "STATUS",
                identity
                        .name(),
                null,
                null,
                new StatusAttributes(
                        identity
                                .programVersion(),
                        identity
                                .protocolVersion(),
                        readiness,
                        updateStatus,
                        text(lastAttemptedAt),
                        text(lastConfirmedAt),
                        installedBuilds,
                        capabilities,
                        null,
                        search
                )
        );
    }

    /** 응답 envelope에 쓰는 준비 상태 */
    public Readiness readiness() {

        return attributes
                .readiness();
    }

    // ISO-8601 문자열, null이면 null
    private static String text(Instant instant) {

        return instant == null
                ? null
                : instant
                        .toString();
    }
}
