package io.github.kangwooju.doclens.mcp.search.dto;

import java.util.Map;

import io.github.kangwooju.doclens.mcp.pack.dto.InstalledPack;
import io.github.kangwooju.doclens.mcp.search.type.SearchMode;

/** 적재한 모델과 Pack별 검색 방식, modelKey와 modelLoadMs는 적재 전이나 실패면 null */
public record SearchState(
        SearchMode requested,
        String modelKey,
        Long modelLoadMs,
        Map<InstalledPack, PackSearch> packs
) {

    /** packs 불변 사본 */
    public SearchState {

        packs = Map
                .copyOf(packs);
    }

    /** 적재 전 상태 */
    public static SearchState pending(SearchMode requested) {

        return new SearchState(
                requested,
                null,
                null,
                Map
                        .of()
        );
    }
}
