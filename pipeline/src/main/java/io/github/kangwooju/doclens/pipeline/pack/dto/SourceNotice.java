package io.github.kangwooju.doclens.pipeline.pack.dto;

import java.util.List;

/** 원본 파일 하나의 알림 줄, url은 문서와 include의 canonicalUrl */
public record SourceNotice(
        String url,
        String rawSha256,
        List<String> lines
) {

    /** 줄 목록 불변 사본 */
    public SourceNotice {
        lines = List
                .copyOf(lines);
    }
}
