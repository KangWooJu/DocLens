package io.github.kangwooju.doclens.mcp.search.dto;

import io.github.kangwooju.doclens.core.pack.dto.PackVectors;
import io.github.kangwooju.doclens.mcp.search.type.SearchFallback;
import io.github.kangwooju.doclens.mcp.search.type.SearchMode;

/** 설치 Pack 하나의 검색 방식, reason은 요청과 다를 때만, modelKey는 Pack 메타 값(없으면 null), vectors는 BM25면 null */
public record PackSearch(
        SearchMode effective,
        SearchFallback reason,
        String modelKey,
        PackVectors vectors
) {
}
