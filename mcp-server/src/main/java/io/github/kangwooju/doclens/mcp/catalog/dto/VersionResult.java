package io.github.kangwooju.doclens.mcp.catalog.dto;

import java.time.Instant;

import io.github.kangwooju.doclens.mcp.pack.dto.InstalledPack;

/** list_versions 결과 하나, id는 `<packId>/<buildId>` */
public record VersionResult(
        String kind,
        String id,
        String text,
        Object citation,
        VersionAttributes attributes
) {

    /** 설치 Pack과 그 packId의 최신 확인 시각(없으면 null) 기준 결과 */
    public static VersionResult from(
            InstalledPack pack,
            Instant lastConfirmedAt
    ) {

        return new VersionResult(
                "VERSION",
                pack
                        .packId() + "/" + pack
                                .buildId(),
                null,
                null,
                new VersionAttributes(
                        pack
                                .project(),
                        pack
                                .exactVersion(),
                        pack
                                .packId(),
                        pack
                                .buildId(),
                        pack
                                .checksum(),
                        pack
                                .publicationSequence(),
                        pack
                                .installedAt()
                                .toString(),
                        lastConfirmedAt == null
                                ? null
                                : lastConfirmedAt
                                        .toString(),
                        pack
                                .capabilities()
                )
        );
    }
}
