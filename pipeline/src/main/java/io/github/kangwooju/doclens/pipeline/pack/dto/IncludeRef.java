package io.github.kangwooju.doclens.pipeline.pack.dto;

/** Pack 문서가 푼 include 하나, 문서 source_map_json includes 항목의 url과 rawSha256 */
public record IncludeRef(
        String url,
        String rawSha256
) {
}
