package io.github.kangwooju.doclens.mcp.update.dto;

import java.util.Map;

import io.github.kangwooju.doclens.mcp.pack.dto.PackUpdateState;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore.PackSnapshot;

/** 설치 잠금 안에서 정한 공개 스냅숏과 갱신 대상별 결과 */
public record LockedUpdate(
        PackSnapshot snapshot,
        Map<String, PackUpdateState> results
) {
}
