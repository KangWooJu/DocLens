package io.github.kangwooju.doclens.mcp.search.dto;

/** get_document_section 입력, fromOrdinal은 이어 읽을 첫 절 ordinal(없으면 null) */
public record SectionRequest(
        String project,
        String exactVersion,
        String buildId,
        String sectionId,
        Integer fromOrdinal
) {
}
