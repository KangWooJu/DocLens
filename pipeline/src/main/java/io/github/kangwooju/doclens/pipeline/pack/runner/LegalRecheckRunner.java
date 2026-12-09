package io.github.kangwooju.doclens.pipeline.pack.runner;

import java.io.IOException;
import java.nio.file.Path;

import io.github.kangwooju.doclens.pipeline.pack.dto.LegalReport;
import io.github.kangwooju.doclens.pipeline.pack.facade.LegalRecheckFacade;

/**
 * 발행 관문 C1 읽기 전용 재검사 명령, 발행 스크립트가 bootJar를 PropertiesLauncher로 실행
 * 인자는 Pack 파일, 보고 JSON, 원본 디렉터리, 결과 JSON 경로, 판정을 마치면 위반 수와 관계없이 0, 인자 오류 2
 */
public final class LegalRecheckRunner {

    // 인스턴스 없음
    private LegalRecheckRunner() {
    }

    /** 재검사 실행, 요약 한 줄은 표준 오류로 */
    public static void main(String[] args) throws IOException {

        if (args.length != 4) {
            System.err
                    .println("usage: LegalRecheckRunner <pack> <legal-report.json> <raw-dir> <out.json>");
            System
                    .exit(2);
        }

        LegalReport report = new LegalRecheckFacade()
                .recheck(
                        Path
                                .of(args[0]),
                        Path
                                .of(args[1]),
                        Path
                                .of(args[2]),
                        Path
                                .of(args[3])
                );
        System.err
                .println("legalRecheck violations=" + report
                        .violations()
                        .size() + " retainedNoticeGroups=" + report
                                .retainedNoticeGroups() + " retainedNoticePaths=" + report
                                        .retainedNoticePaths());
    }
}
