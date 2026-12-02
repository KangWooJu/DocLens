package io.github.kangwooju.doclens.mcp.search.dto;

import java.util.List;

import io.github.kangwooju.doclens.mcp.global.response.type.Readiness;
import io.github.kangwooju.doclens.mcp.pack.dto.ResolvedPack;

/** get_document_section 응답 데이터, 절은 절 ordinal 순 */
public record SectionPage(
        Readiness readiness,
        ResolvedPack resolved,
        List<SectionResult> sections
) {

    /** 절 목록 불변 사본 */
    public SectionPage {

        sections = List
                .copyOf(sections);
    }
}
