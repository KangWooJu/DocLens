package io.github.kangwooju.doclens.mcp.update.type;

/** Pack 갱신 실패 사유, update-state.json의 errorCode */
public enum UpdateFailure {

    CONFIG_INVALID,
    LOCK_FAILED,
    INVALID_PACK_ID,
    S3_ERROR,
    REDIRECT_REFUSED,
    NOT_PUBLISHED,
    MANIFEST_CHANGED,
    MANIFEST_INVALID,
    TIMEOUT,
    TOO_LARGE,
    SIZE_MISMATCH,
    CHECKSUM_MISMATCH,
    PACK_INVALID,
    PATH_REFUSED,
    MOVE_FAILED,
    WRITE_FAILED,
    NOT_SELECTED,
    UNEXPECTED
}
