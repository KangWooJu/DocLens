package io.github.kangwooju.doclens.mcp.update.dto;

import java.util.Map;

import io.github.kangwooju.doclens.mcp.pack.dto.PackUpdateState;

/** update-state.json 내용, packId별 갱신 기록 */
public record UpdateState(
        Map<String, PackUpdateState> packs
) {

    /** packs 불변 사본, null이면 빈 지도 */
    public UpdateState {

        packs = packs == null
                ? Map
                        .of()
                : Map
                        .copyOf(packs);
    }
}
