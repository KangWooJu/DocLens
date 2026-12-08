package io.github.kangwooju.doclens.core.embedding.dto;

import java.util.Map;
import java.util.regex.Pattern;

import io.github.kangwooju.doclens.core.embedding.type.EmbeddingRole;
import io.github.kangwooju.doclens.core.json.CanonicalJson;

/**
 * 임베딩 모델 계약, 값으로 주입
 * files는 파일 이름별 `sha256:` hash, selftestVector는 selftest 질의의 기대 벡터
 */
public record EmbeddingContract(
        String model,
        String revision,
        Map<String, String> files,
        int dimension,
        String queryPrefix,
        String passagePrefix,
        String pooling,
        String normalization,
        int maxTokens,
        String truncation,
        int inputFormatVersion,
        float[] selftestVector
) {

    private static final Pattern SHA256_ID = Pattern
            .compile("sha256:[0-9a-f]{64}");

    /** 빈 칸, 형식이 틀린 파일 hash, 차원과 다른 selftest 벡터 거절, 배열과 맵은 사본 */
    public EmbeddingContract {

        for (String text : new String[] {
                model,
                revision,
                queryPrefix,
                passagePrefix,
                pooling,
                normalization,
                truncation
        }) {
            if (text == null
                    || text
                            .isBlank()) {
                throw new IllegalArgumentException("embedding contract text fields must not be blank");
            }
        }

        if (dimension <= 0
                || maxTokens <= 0
                || inputFormatVersion <= 0) {
            throw new IllegalArgumentException("embedding contract numbers must be positive");
        }

        if (files == null
                || files
                        .isEmpty()
                || !files
                        .values()
                        .stream()
                        .allMatch(hash -> SHA256_ID
                                .matcher(hash)
                                .matches())) {
            throw new IllegalArgumentException("embedding contract files must map names to sha256:<64 lowercase hex>");
        }

        if (selftestVector == null
                || selftestVector.length != dimension) {
            throw new IllegalArgumentException("selftestVector length must equal dimension " + dimension);
        }

        files = Map
                .copyOf(files);
        selftestVector = selftestVector
                .clone();
    }

    /** selftest 기대 벡터 사본 */
    @Override
    public float[] selftestVector() {

        return selftestVector
                .clone();
    }

    /** 역할별 접두어, enum switch는 dto 패키지에 합성 클래스를 만들어 비교식으로 씀 */
    public String prefix(EmbeddingRole role) {

        return role == EmbeddingRole.QUERY
                ? queryPrefix
                : passagePrefix;
    }

    /** modelKey의 canonical JSON 원문, 런타임 버전과 스레드, selftest 벡터는 넣지 않음 */
    public String canonicalPreimage() {

        return CanonicalJson
                .write(Map
                        .of(
                                "model",
                                model,
                                "revision",
                                revision,
                                "files",
                                files,
                                "dimension",
                                dimension,
                                "prefixes",
                                Map
                                        .of(
                                                "query",
                                                queryPrefix,
                                                "passage",
                                                passagePrefix
                                        ),
                                "pooling",
                                pooling,
                                "normalization",
                                normalization,
                                "maxTokens",
                                maxTokens,
                                "truncation",
                                truncation,
                                "inputFormatVersion",
                                inputFormatVersion
                        ));
    }

    /** 같은 계약의 벡터끼리만 비교하게 하는 `sha256:` 키 */
    public String modelKey() {

        return CanonicalJson
                .sha256(canonicalPreimage());
    }
}
