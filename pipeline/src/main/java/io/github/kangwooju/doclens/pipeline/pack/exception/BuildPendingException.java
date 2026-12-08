package io.github.kangwooju.doclens.pipeline.pack.exception;

/** 원본 객체가 아직 없어 RUNNING으로 남은 Build 또는 같은 readyRun을 처리 중인 요청, 같은 요청을 다시 보내면 이어 감 */
public class BuildPendingException extends RuntimeException {

    // 이미 만든 message로 생성
    private BuildPendingException(String message) {

        super(message);
    }

    /** 원본 객체가 아직 없어 RUNNING인 Build */
    public static BuildPendingException running(String buildId) {

        return new BuildPendingException("build " + buildId + " is still running: some raw objects are not stored yet");
    }

    /** 같은 readyRun을 앞선 요청이 처리 중, 끝난 뒤 같은 본문 재전송은 그 receipt */
    public static BuildPendingException inFlight(String readyRunId) {

        return new BuildPendingException("readyRun " + readyRunId + " is being processed by an earlier request: resend the same body later");
    }
}
