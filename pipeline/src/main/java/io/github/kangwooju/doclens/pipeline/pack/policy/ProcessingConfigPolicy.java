package io.github.kangwooju.doclens.pipeline.pack.policy;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.core.json.CanonicalJson;
import io.github.kangwooju.doclens.core.pack.type.VariantGroupType;
import io.github.kangwooju.doclens.pipeline.pack.dto.EmbeddingProfile;
import io.github.kangwooju.doclens.pipeline.pack.dto.ProcessingConfig;
import io.github.kangwooju.doclens.pipeline.pack.dto.ProcessingConfigInputs;
import io.github.kangwooju.doclens.pipeline.parse.dto.AsciidocRules;
import io.github.kangwooju.doclens.pipeline.parse.dto.ParserProfile;

/**
 * 결과에 영향을 주는 설정의 preimage와 처리 설정 hash
 * Map, List, String, Integer만으로 조립하고 enum은 이름, Set은 code point 정렬 목록, 승인 증거 fixtureHashes는 제외
 */
@Component
public class ProcessingConfigPolicy {

    /** preimage 형식 이름 */
    public static final String KIND = "processing-config-v1";

    /**
     * Pack 메타 출처 표기, 저작권과 라이선스와 DocLens 변경과 비보증 문구, Pack 논리 내용이라 preimage에 포함
     * 출처가 Spring Boot 하나일 때만 맞는 전역 문구, 두 번째 project가 들어오면 출처별 데이터로
     */
    public static final String SOURCE_ATTRIBUTION = "Spring Boot reference documentation and examples from github.com/spring-projects/spring-boot"
            + " (each document URL pins the commit), Copyright 2012-present the original author or authors,"
            + " licensed under the Apache License 2.0 (https://www.apache.org/licenses/LICENSE-2.0)."
            + " Converted from AsciiDoc, split and chunked by DocLens; not affiliated with or endorsed by Broadcom."
            + " Spring is a trademark of Broadcom Inc. and/or its subsidiaries.";

    /** Pack 메타 생성자, 버전을 넣지 않아 다른 프로세스가 내보내도 같은 값 */
    public static final String CREATED_BY = "doclens-pipeline";

    /** Pack 메타 비보증 문구, DISCLAIMER.md 영어 목적 문구와 상표 귀속 문장 */
    public static final String DISCLAIMER = "DocLens is a non-commercial personal project. Its aim is to reduce the tokens an AI agent"
            + " spends on documentation lookups and to make the evidence behind its answers more reliable."
            + " All rights to the source documentation in Packs remain with its original authors (the Spring"
            + " project contributors, VMware and Broadcom), and every original is in the Spring project's"
            + " repositories.\n\n"
            + "DocLens is not an official product of the Spring project, VMware or Broadcom, and it is not"
            + " affiliated with or endorsed by them.\n\n"
            + "Spring is a trademark of Broadcom Inc. and/or its subsidiaries.";

    // 변경 표시 문장의 앞과 뒤, 벡터 Pack은 사이에 임베딩 모델 구절
    private static final String MODIFICATIONS_HEAD = "Converted from AsciiDoc, split into sections and chunks";

    private static final String MODIFICATIONS_TAIL = " by DocLens. The original files are unchanged at the commits listed in sources.";

    // 변경 표시의 모델 revision 길이
    private static final int SHORT_REVISION = 7;

    /** 임베딩이 꺼진 입력값의 canonical preimage와 그 SHA-256 */
    public ProcessingConfig create(ProcessingConfigInputs inputs) {

        return create(
                inputs,
                null
        );
    }

    /** 입력값의 canonical preimage와 그 SHA-256, 임베딩 profile이 있을 때만 embedding 블록 */
    public ProcessingConfig create(
            ProcessingConfigInputs inputs,
            EmbeddingProfile embedding
    ) {

        Map<String, Object> root = preimage(
                inputs,
                embedding == null ? modifications(
                        null,
                        null
                ) : modifications(
                        embedding
                                .contract()
                                .model(),
                        embedding
                                .contract()
                                .revision()
                )
        );

        if (embedding != null) {
            root
                    .put(
                            "embedding",
                            embedding(embedding)
                    );
        }

        String preimage = CanonicalJson
                .write(root);

        return new ProcessingConfig(
                CanonicalJson
                        .sha256(preimage),
                preimage,
                inputs
                        .parserPolicyVersion(),
                inputs
                        .chunkerPolicyVersion()
        );
    }

    /** Pack 메타 변경 표시, 임베딩 모델이 있으면 모델과 짧은 revision 구절 포함, buildId 없음 */
    public static String modifications(
            String model,
            String revision
    ) {

        if (model == null) {
            return MODIFICATIONS_HEAD + MODIFICATIONS_TAIL;
        }

        return MODIFICATIONS_HEAD + ", and embedded with " + model + "@" + revision
                .substring(
                        0,
                        Math
                                .min(
                                        SHORT_REVISION,
                                        revision
                                                .length()
                                )
                ) + MODIFICATIONS_TAIL;
    }

    /** 요청 hash가 설정 hash와 같은지 여부 */
    public boolean matches(
            String requestedHash,
            ProcessingConfig config
    ) {

        return config
                .hash()
                .equals(requestedHash);
    }

    // 입력값 전체와 변경 표시 문장의 preimage 객체
    private static Map<String, Object> preimage(
            ProcessingConfigInputs inputs,
            String modifications
    ) {

        Map<String, Object> artifacts = new HashMap<>();
        artifacts
                .put(
                        "structuredDocumentSchemaVersion",
                        inputs
                                .structuredDocumentSchemaVersion()
                );

        Map<String, Object> chunker = new HashMap<>();
        chunker
                .put(
                        "policyVersion",
                        inputs
                                .chunkerPolicyVersion()
                );
        chunker
                .put(
                        "targetBytes",
                        inputs
                                .targetBytes()
                );
        chunker
                .put(
                        "maxBytes",
                        inputs
                                .maxBytes()
                );
        chunker
                .put(
                        "maxBlocks",
                        inputs
                                .maxBlocks()
                );
        chunker
                .put(
                        "overlapMaxBytes",
                        inputs
                                .overlapMaxBytes()
                );
        chunker
                .put(
                        "headerRepeatMaxBytes",
                        inputs
                                .headerRepeatMaxBytes()
                );
        chunker
                .put(
                        "separator",
                        inputs
                                .separator()
                );

        Map<String, Object> identifiers = new HashMap<>();
        identifiers
                .put(
                        "codePatterns",
                        inputs
                                .identifierPatterns()
                );
        identifiers
                .put(
                        "maxLength",
                        inputs
                                .identifierMaxLength()
                );

        Map<String, Object> pack = new HashMap<>();
        pack
                .put(
                        "sourceAttribution",
                        inputs
                                .sourceAttribution()
                );
        pack
                .put(
                        "createdBy",
                        inputs
                                .createdBy()
                );
        pack
                .put(
                        "legalDigest",
                        inputs
                                .legalDigest()
                );
        pack
                .put(
                        "disclaimer",
                        inputs
                                .disclaimer()
                );
        pack
                .put(
                        "modifications",
                        modifications
                );
        pack
                .put(
                        "licenseNames",
                        new HashMap<String, Object>(inputs
                                .licenseNames())
                );

        Map<String, Object> parser = new HashMap<>();
        parser
                .put(
                        "policyVersion",
                        inputs
                                .parserPolicyVersion()
                );
        parser
                .put(
                        "jsoupVersion",
                        inputs
                                .jsoupVersion()
                );
        parser
                .put(
                        "asciidoctorjVersion",
                        inputs
                                .asciidoctorjVersion()
                );
        parser
                .put(
                        "jrubyVersion",
                        inputs
                                .jrubyVersion()
                );
        parser
                .put(
                        "codeMaxBytes",
                        inputs
                                .codeMaxBytes()
                );
        parser
                .put(
                        "profiles",
                        inputs
                                .profiles()
                                .stream()
                                .sorted(Comparator
                                        .comparing(
                                                ParserProfile::profileId,
                                                CanonicalJson::compareCodePoints
                                        )
                                        .thenComparing(
                                                ParserProfile::profileVersion,
                                                CanonicalJson::compareCodePoints
                                        ))
                                .map(ProcessingConfigPolicy::profile)
                                .toList()
                );

        Map<String, Object> root = new HashMap<>();
        root
                .put(
                        "kind",
                        KIND
                );
        root
                .put(
                        "artifacts",
                        artifacts
                );
        root
                .put(
                        "chunker",
                        chunker
                );
        root
                .put(
                        "identifiers",
                        identifiers
                );
        root
                .put(
                        "pack",
                        pack
                );
        root
                .put(
                        "parser",
                        parser
                );

        return root;
    }

    // 임베딩 블록, modelKey가 계약 전체(파일 hash, 접두어, pooling, 잘림)를 고정하고 묶음 크기는 벡터 bytes를 바꿈
    private static Map<String, Object> embedding(EmbeddingProfile profile) {

        Map<String, Object> embedding = new HashMap<>();
        embedding
                .put(
                        "modelKey",
                        profile
                                .contract()
                                .modelKey()
                );
        embedding
                .put(
                        "model",
                        profile
                                .contract()
                                .model()
                );
        embedding
                .put(
                        "revision",
                        profile
                                .contract()
                                .revision()
                );
        embedding
                .put(
                        "dimension",
                        profile
                                .contract()
                                .dimension()
                );
        embedding
                .put(
                        "batchSize",
                        profile
                                .batchSize()
                );

        return embedding;
    }

    // 프로필 하나의 preimage, fixtureHashes 제외
    private static Map<String, Object> profile(ParserProfile profile) {

        Map<String, Object> tabSelectors = new HashMap<>();
        tabSelectors
                .put(
                        "group",
                        profile
                                .tabSelectors()
                                .group()
                );
        tabSelectors
                .put(
                        "tab",
                        profile
                                .tabSelectors()
                                .tab()
                );

        Map<String, Object> groupTypes = new HashMap<>();

        for (Map.Entry<VariantGroupType, Set<String>> entry : profile
                .groupTypes()
                .entrySet()) {
            groupTypes
                    .put(
                            entry
                                    .getKey()
                                    .name(),
                            sorted(entry
                                    .getValue())
                    );
        }

        Map<String, Object> map = new HashMap<>();
        map
                .put(
                        "profileId",
                        profile
                                .profileId()
                );
        map
                .put(
                        "profileVersion",
                        profile
                                .profileVersion()
                );
        map
                .put(
                        "project",
                        profile
                                .project()
                );
        map
                .put(
                        "documentType",
                        profile
                                .documentType()
                                .name()
                );
        map
                .put(
                        "urlPattern",
                        profile
                                .urlPattern()
                );
        map
                .put(
                        "rootSelector",
                        profile
                                .rootSelector()
                );
        map
                .put(
                        "excludedSelectors",
                        profile
                                .excludedSelectors()
                );
        map
                .put(
                        "headingSelectors",
                        profile
                                .headingSelectors()
                );
        map
                .put(
                        "tabSelectors",
                        tabSelectors
                );
        map
                .put(
                        "versionMarkerRule",
                        profile
                                .versionMarkerRule()
                                .name()
                );
        map
                .put(
                        "approvalState",
                        profile
                                .approvalState()
                                .name()
                );
        map
                .put(
                        "defaultTabRule",
                        profile
                                .defaultTabRule()
                                .name()
                );
        map
                .put(
                        "preferredDefaultLabels",
                        profile
                                .preferredDefaultLabels()
                );
        map
                .put(
                        "canonicalLabels",
                        new HashMap<String, Object>(profile
                                .canonicalLabels())
                );
        map
                .put(
                        "groupTypes",
                        groupTypes
                );
        map
                .put(
                        "asciidoc",
                        asciidoc(profile
                                .asciidoc())
                );

        return map;
    }

    // AsciiDoc 규칙 전체의 preimage, HTML 프로필은 null
    private static Map<String, Object> asciidoc(AsciidocRules rules) {

        if (rules == null) {
            return null;
        }

        Map<String, Object> map = new HashMap<>();
        map
                .put(
                        "readerUrlRoot",
                        rules
                                .readerUrlRoot()
                );
        map
                .put(
                        "sourceViewRoot",
                        rules
                                .sourceViewRoot()
                );
        map
                .put(
                        "antoraModulesPath",
                        rules
                                .antoraModulesPath()
                );
        map
                .put(
                        "rootExamplesPath",
                        rules
                                .rootExamplesPath()
                );
        map
                .put(
                        "includeCodePaths",
                        new HashMap<String, Object>(rules
                                .includeCodePaths())
                );
        map
                .put(
                        "generatedIncludes",
                        rules
                                .generatedIncludes()
                );
        map
                .put(
                        "linkAttributePrefixes",
                        rules
                                .linkAttributePrefixes()
                );
        map
                .put(
                        "residueAllowlist",
                        rules
                                .residueAllowlist()
                );
        map
                .put(
                        "attributes",
                        new HashMap<String, Object>(rules
                                .attributes())
                );
        map
                .put(
                        "exactVersionAttribute",
                        rules
                                .exactVersionAttribute()
                );
        map
                .put(
                        "documentPath",
                        rules
                                .documentPath()
                );

        return map;
    }

    // 집합을 code point 순 목록으로
    private static List<String> sorted(Set<String> values) {

        List<String> list = new ArrayList<>(values);
        list
                .sort(CanonicalJson::compareCodePoints);

        return list;
    }
}
