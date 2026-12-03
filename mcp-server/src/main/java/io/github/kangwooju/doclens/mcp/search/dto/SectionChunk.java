package io.github.kangwooju.doclens.mcp.search.dto;

/** 절에 속한 청크 하나, text는 코드 탭의 기본 변형만 담은 청크 본문 */
public record SectionChunk(
        String chunkId,
        String text
) {

    /** chunkId를 뺀 청크 */
    public CompactSectionChunk withoutProvenance() {

        return new CompactSectionChunk(text);
    }
}
