package io.github.kangwooju.doclens.mcp.search.dto;

import java.util.List;

import io.github.kangwooju.doclens.mcp.global.response.type.Readiness;
import io.github.kangwooju.doclens.mcp.pack.dto.ResolvedPack;

/** search_docs 응답 데이터, intros는 results에 하위 절이 여럿 나온 부모 절의 도입부, retrieval은 BM25 요청이면 null */
public record SearchPage(
        Readiness readiness,
        ResolvedPack resolved,
        List<ChunkResult> results,
        List<ChunkResult> intros,
        Retrieval retrieval
) {

    /** 결과와 도입부 목록 불변 사본 */
    public SearchPage {

        results = List
                .copyOf(results);
        intros = List
                .copyOf(intros);
    }
}
