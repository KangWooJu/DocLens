package io.github.kangwooju.doclens.mcp.search.dto;

import java.util.List;

/** get_status search 칸, modelKey와 modelLoadMs는 적재 전이나 실패면 null */
public record SearchStatus(
        String modeRequested,
        String modelKey,
        Long modelLoadMs,
        List<PackSearchStatus> packs
) {

    /** packs 불변 사본 */
    public SearchStatus {

        packs = List
                .copyOf(packs);
    }
}
