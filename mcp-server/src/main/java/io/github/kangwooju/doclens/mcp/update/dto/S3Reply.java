package io.github.kangwooju.doclens.mcp.update.dto;

/** S3 GET 한 번의 응답 상태 코드와 S3 XML 오류 본문의 Code, 성공이면 errorCode는 null */
public record S3Reply(
        int statusCode,
        String errorCode
) {

    /** 성공 응답 */
    public static S3Reply ok() {

        return new S3Reply(
                200,
                null
        );
    }
}
