package io.github.kangwooju.doclens.mcp.catalog.dto;

import java.util.List;

/** VERSION 결과 속성, lastConfirmedAt은 그 packId를 S3에서 최신으로 확인한 마지막 시각(없으면 null) */
public record VersionAttributes(
        String projectId,
        String exactVersion,
        String packId,
        String buildId,
        String checksum,
        Long publicationSequence,
        String installedAt,
        String lastConfirmedAt,
        List<String> capabilities
) {

    /** capabilities 불변 사본 */
    public VersionAttributes {

        capabilities = List
                .copyOf(capabilities);
    }
}
