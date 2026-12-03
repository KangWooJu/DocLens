package io.github.kangwooju.doclens.mcp.search.dto;

import java.util.List;

import io.github.kangwooju.doclens.mcp.pack.dto.InstalledPack;

/** get_document_section 결과 절 하나, 인용은 search_docs와 같은 형식 */
public record SectionResult(
        String kind,
        String id,
        Citation citation,
        SectionAttributes attributes,
        List<SectionChunk> chunks
) {

    /** 청크 목록 불변 사본 */
    public SectionResult {

        chunks = List
                .copyOf(chunks);
    }

    /** 절 트리 행과 설치 Pack으로 만든 결과 */
    public static SectionResult from(
            SectionHit hit,
            InstalledPack pack
    ) {

        return new SectionResult(
                "SECTION",
                hit
                        .sectionId(),
                Citation
                        .of(
                                hit
                                        .source(),
                                hit
                                        .url(),
                                hit
                                        .headingPath(),
                                hit
                                        .anchor(),
                                hit
                                        .exactVersion(),
                                hit
                                        .applicability(),
                                pack
                        ),
                new SectionAttributes(
                        hit
                                .documentId(),
                        hit
                                .sectionId(),
                        hit
                                .parentSectionId(),
                        hit
                                .ordinal()
                ),
                hit
                        .chunks()
        );
    }

    /** 인용의 sourcePointer만 비운 결과 */
    public SectionResult withoutSourcePointer() {

        return new SectionResult(
                kind,
                id,
                citation
                        .withoutSourcePointer(),
                attributes,
                chunks
        );
    }

    /** 인용과 청크의 출처 상세를 뺀 결과 */
    public CompactSectionResult withoutProvenance() {

        return new CompactSectionResult(
                kind,
                id,
                citation
                        .withoutProvenance(),
                attributes,
                chunks
                        .stream()
                        .map(SectionChunk::withoutProvenance)
                        .toList()
        );
    }
}
