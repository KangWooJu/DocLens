package io.github.kangwooju.doclens.pipeline.pack.dto;

import java.util.List;
import java.util.Map;

/** 발행한 Pack에서 읽은 C1 검사 재료, pack_meta 키별 JSON 텍스트, 문서별 include, 문서별 청크와 탭 변형 글 */
public record PublishedPackView(
        Map<String, String> meta,
        Map<String, List<IncludeRef>> includes,
        Map<String, List<String>> chunkTexts
) {

    /** 대응표 불변 사본 */
    public PublishedPackView {
        meta = Map
                .copyOf(meta);
        includes = Map
                .copyOf(includes);
        chunkTexts = Map
                .copyOf(chunkTexts);
    }
}
