package io.github.kangwooju.doclens.mcp.update.dto;

/** 순번 탐색 결과, 찾은 가장 큰 발행 번호와 그 manifest bytes */
public record ProbeResult(
        long latestSequence,
        byte[] manifest
) {
}
