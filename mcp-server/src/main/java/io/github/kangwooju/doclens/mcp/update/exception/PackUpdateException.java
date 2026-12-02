package io.github.kangwooju.doclens.mcp.update.exception;

import io.github.kangwooju.doclens.mcp.update.type.UpdateFailure;

/** 닫힌 실패 사유를 담은 Pack 갱신 실패 */
public class PackUpdateException extends RuntimeException {

    private final UpdateFailure reason;

    /** 사유와 설명 */
    public PackUpdateException(
            UpdateFailure reason,
            String message
    ) {

        super(reason + ": " + message);
        this.reason = reason;
    }

    /** 사유와 설명, 원인 예외 */
    public PackUpdateException(
            UpdateFailure reason,
            String message,
            Throwable cause
    ) {

        super(
                reason + ": " + message,
                cause
        );
        this.reason = reason;
    }

    /** 실패 사유 */
    public UpdateFailure reason() {

        return reason;
    }
}
