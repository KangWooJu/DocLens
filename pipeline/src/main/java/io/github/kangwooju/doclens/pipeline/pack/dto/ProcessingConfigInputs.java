package io.github.kangwooju.doclens.pipeline.pack.dto;

import java.util.List;
import java.util.Map;

import io.github.kangwooju.doclens.pipeline.parse.dto.ParserProfile;

/** 처리 설정 hash의 입력값 전부, Service가 실제 상수에서 채우고 Policy는 이 값만 씀 */
public record ProcessingConfigInputs(
        String parserPolicyVersion,
        String chunkerPolicyVersion,
        String jsoupVersion,
        String asciidoctorjVersion,
        String jrubyVersion,
        int structuredDocumentSchemaVersion,
        int codeMaxBytes,
        int targetBytes,
        int maxBytes,
        int maxBlocks,
        int overlapMaxBytes,
        int headerRepeatMaxBytes,
        String separator,
        List<String> identifierPatterns,
        int identifierMaxLength,
        String sourceAttribution,
        String createdBy,
        List<ParserProfile> profiles,
        String legalDigest,
        String disclaimer,
        Map<String, String> licenseNames
) {

    /** 목록과 라이선스 이름표 불변 사본 */
    public ProcessingConfigInputs {
        licenseNames = Map
                .copyOf(licenseNames);
        identifierPatterns = List
                .copyOf(identifierPatterns);
        profiles = List
                .copyOf(profiles);
    }
}
