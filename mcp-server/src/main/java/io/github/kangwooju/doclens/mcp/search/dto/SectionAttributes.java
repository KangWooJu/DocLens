package io.github.kangwooju.doclens.mcp.search.dto;

/** SECTION 결과 속성, 뿌리 절의 parentSectionId는 null, ordinal은 문서 안 절 순서 */
public record SectionAttributes(
        String documentId,
        String sectionId,
        String parentSectionId,
        int ordinal
) {
}
