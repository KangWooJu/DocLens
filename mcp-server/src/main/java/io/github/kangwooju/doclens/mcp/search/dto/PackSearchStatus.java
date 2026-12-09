package io.github.kangwooju.doclens.mcp.search.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/** get_status search.packs 한 줄, reason은 modeEffective가 요청과 다를 때만 */
public record PackSearchStatus(
        String buildId,
        String modeEffective,
        @JsonInclude(JsonInclude.Include.NON_NULL) String reason,
        String modelKey
) {
}
