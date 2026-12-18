package io.github.kangwooju.doclens.pipeline.pack.dto;

/**
 * 출처 버전 하나의 법적 원본 고정본, source.json 값과 두 파일의 글과 실제 sha256
 * 선언 sha256은 source.json 값, 파일 sha256은 저장소 파일 bytes 값, 둘 다 접두어 없는 hex
 * copyrightYear는 NOTICE 틀 ${copyright} 자리 값, 없으면 빈 문자열
 * copyTerms 세 값은 문서 복제 조건 문단의 상류 파일 경로, 그 파일 sha256, 고정한 문단 글, 없으면 빈 문자열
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
        String noticeText,
        String copyrightYear,
        String copyTermsPath,
        String copyTermsSha256,
        String copyTermsText
) {

    /** 두 파일 bytes가 source.json의 sha256과 같은지 여부 */
    public boolean filesMatch() {

        return licenseSha256
                .equals(licenseFileSha256) && noticeSha256
                        .equals(noticeFileSha256);
    }
}
