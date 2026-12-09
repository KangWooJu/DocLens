package io.github.kangwooju.doclens.pipeline.pack.dto;

/**
 * 출처 버전 하나의 법적 원본 고정본, source.json 값과 두 파일의 글과 실제 sha256
 * 선언 sha256은 source.json 값, 파일 sha256은 저장소 파일 bytes 값, 둘 다 접두어 없는 hex
 */
public record LegalCopy(
        String project,
        String exactVersion,
        String repository,
        String tag,
        String commit,
        String license,
        String licensePath,
        String licenseSha256,
        String licenseFileSha256,
        String licenseText,
        String noticePath,
        String noticeSha256,
        String noticeFileSha256,
        String noticeText
) {

    /** 두 파일 bytes가 source.json의 sha256과 같은지 여부 */
    public boolean filesMatch() {

        return licenseSha256
                .equals(licenseFileSha256) && noticeSha256
                        .equals(noticeFileSha256);
    }
}
