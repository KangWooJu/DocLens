package io.github.kangwooju.doclens.maintenance.exception;

/**
 * 명령, 옵션, 값 형식 오류, 종료 코드 2
 */
public class UsageException extends RuntimeException {

    /** 사용자에게 보일 메시지 */
    public UsageException(String message) {

        super(message);
    }
}
