package io.github.kangwooju.doclens.mcp.update.dto;

/** 검증을 통과한 publication manifest 중 MCP가 쓰는 필드와 원본 bytes */
public record PublicationManifest(
        String packId,
        long publicationSequence,
        String buildId,
        String objectKey,
        String checksum,
        long sizeBytes,
        byte[] bytes
) {

    /** checksum의 hex, 설치 파일 이름 */
    public String hex() {

        return checksum
                .substring("sha256:"
                        .length());
    }
}
