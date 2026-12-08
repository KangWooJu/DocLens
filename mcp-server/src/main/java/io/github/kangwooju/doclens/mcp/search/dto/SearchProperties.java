package io.github.kangwooju.doclens.mcp.search.dto;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;

import io.github.kangwooju.doclens.core.embedding.dto.EmbeddingContract;
import io.github.kangwooju.doclens.mcp.search.type.SearchMode;

/**
 * 검색 방식 설정, 프로세스 환경 변수 DOCLENS_SEARCH_MODE, DOCLENS_MODEL_DIR에서만 읽음
 * DOCLENS_SEARCH_MODE가 없으면 HYBRID(Phase 4 측정 채택, 정본 43.128)
 * invalidMode는 읽지 못한 DOCLENS_SEARCH_MODE 값(정상이면 null), 그때 mode는 BM25
 */
public record SearchProperties(
        SearchMode mode,
        String invalidMode,
        EmbeddingContract contract,
        Path modelDir,
        Path cacheRoot
) {

    /** 검색 방식 환경 변수 이름 */
    public static final String MODE_VARIABLE = "DOCLENS_SEARCH_MODE";

    /** 모델 폴더 환경 변수 이름 */
    public static final String MODEL_DIR_VARIABLE = "DOCLENS_MODEL_DIR";

    /** 환경 변수와 캐시 루트, 계약으로 만든 설정, 모델 폴더 기본값은 `<캐시>/models/<modelKey hex>` */
    public static SearchProperties from(
            Map<String, String> environment,
            Path cacheRoot,
            EmbeddingContract contract
    ) {

        String modeValue = value(
                environment,
                MODE_VARIABLE
        );
        SearchMode mode = mode(modeValue);
        String modelDir = value(
                environment,
                MODEL_DIR_VARIABLE
        );

        return new SearchProperties(
                mode != null
                        ? mode
                        : modeValue == null
                                ? SearchMode.HYBRID
                                : SearchMode.BM25,
                modeValue != null && mode == null
                        ? modeValue
                        : null,
                contract,
                modelDir != null && Path
                        .of(modelDir)
                        .isAbsolute()
                                ? Path
                                        .of(modelDir)
                                : cacheRoot
                                        .resolve("models")
                                        .resolve(contract
                                                .modelKey()
                                                .substring("sha256:"
                                                        .length())),
                cacheRoot
        );
    }

    // 소문자 이름의 검색 방식, 없거나 모르는 값이면 null
    private static SearchMode mode(String value) {

        if (value == null) {
            return null;
        }

        for (SearchMode mode : SearchMode
                .values()) {
            if (mode
                    .wireValue()
                    .equals(value
                            .toLowerCase(Locale.ROOT))) {
                return mode;
            }
        }

        return null;
    }

    // 공백을 뺀 환경 변수 값, 없거나 비면 null
    private static String value(
            Map<String, String> environment,
            String name
    ) {

        String value = environment
                .get(name);

        return value == null || value
                .isBlank()
                ? null
                : value
                        .strip();
    }
}
