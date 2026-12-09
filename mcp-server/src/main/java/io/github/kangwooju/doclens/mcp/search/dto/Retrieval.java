package io.github.kangwooju.doclens.mcp.search.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/** search_docs 응답의 검색 방식, reason은 used가 requested와 다를 때만 */
public record Retrieval(
        String requested,
        String used,
        @JsonInclude(JsonInclude.Include.NON_NULL) String reason
) {
}
