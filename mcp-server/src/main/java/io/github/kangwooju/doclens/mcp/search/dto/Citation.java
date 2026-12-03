package io.github.kangwooju.doclens.mcp.search.dto;

import java.util.List;

import io.github.kangwooju.doclens.mcp.pack.dto.InstalledPack;

/**
 * 검색 결과 인용, Pack에 있는 출처 값만 포함
 * url은 공개 문서 주소가 있으면 그 값, 없으면 문서 수집 주소
 */
public record Citation(
        String url,
        String sourceUrl,
        String originalUrl,
        String finalUrl,
        List<String> headingPath,
        String anchor,
        String packId,
        String buildId,
        String exactVersion,
        String applicability,
        String checksum,
        List<String> blockIds,
        List<SourcePointer> sourcePointer
) {

    /** 목록 불변 사본 */
    public Citation {

        headingPath = List
                .copyOf(headingPath);
        blockIds = List
                .copyOf(blockIds);
        sourcePointer = List
                .copyOf(sourcePointer);
    }

    /** 출처 값과 절 위치, 설치 Pack으로 만든 인용, 공개 문서 주소가 없으면 documentUrl */
    public static Citation of(
            CitationSource source,
            String documentUrl,
            List<String> headingPath,
            String anchor,
            String exactVersion,
            String applicability,
            InstalledPack pack
    ) {

        return new Citation(
                source
                        .readerUrl() != null
                        ? source
                                .readerUrl()
                        : documentUrl,
                source
                        .sourceUrl(),
                source
                        .originalUrl(),
                source
                        .finalUrl(),
                headingPath,
                anchor,
                pack
                        .packId(),
                pack
                        .buildId(),
                exactVersion,
                applicability,
                pack
                        .checksum(),
                source
                        .blockIds(),
                source
                        .sourcePointer()
        );
    }

    /** sourcePointer만 빈 목록으로 바꾼 인용 */
    public Citation withoutSourcePointer() {

        return new Citation(
                url,
                sourceUrl,
                originalUrl,
                finalUrl,
                headingPath,
                anchor,
                packId,
                buildId,
                exactVersion,
                applicability,
                checksum,
                blockIds,
                List
                        .of()
        );
    }

    /** 원본 주소, Pack 식별 값, blockIds를 뺀 인용 */
    public CompactCitation withoutProvenance() {

        return new CompactCitation(
                url,
                headingPath,
                anchor,
                exactVersion,
                applicability,
                sourcePointer
        );
    }
}
