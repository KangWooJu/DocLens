package io.github.kangwooju.doclens.mcp.pack.dto;

import java.time.Instant;

import io.github.kangwooju.doclens.mcp.global.response.type.UpdateStatus;

/** packId 하나의 갱신 결과, 시각은 기록이 없으면 null, errorCode는 실패 사유 */
public record PackUpdateState(
        UpdateStatus updateStatus,
        Instant lastAttemptedAt,
        Instant lastConfirmedAt,
        String errorCode
) {
}
