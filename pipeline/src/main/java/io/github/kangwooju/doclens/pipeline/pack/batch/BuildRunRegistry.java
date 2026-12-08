package io.github.kangwooju.doclens.pipeline.pack.batch;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.pipeline.pack.dto.BuildRequest;
import io.github.kangwooju.doclens.pipeline.pack.dto.BuildState;
import io.github.kangwooju.doclens.pipeline.pack.dto.ExportTarget;
import io.github.kangwooju.doclens.pipeline.pack.dto.PackRecord;

/**
 * 실행 중인 Job의 요청과 Step 사이 값, job_key마다 하나
 * Job은 요청 스레드에서 동기로 돌고 재시작은 늘 재전송 요청에서 시작하므로 메모리에만 둠
 * ExecutionContext에는 업무 값을 넣지 않음(기본 Java 직렬화와 허용 패키지 필터)
 */
@Component
public class BuildRunRegistry {

    private final ConcurrentMap<String, BuildRun> runs = new ConcurrentHashMap<>();

    /** 실행 시작 전 등록 */
    public void put(
            String jobKey,
            BuildRun run
    ) {

        runs
                .put(
                        jobKey,
                        run
                );
    }

    /** 등록된 실행, 없으면 IllegalStateException */
    public BuildRun get(String jobKey) {

        BuildRun run = runs
                .get(jobKey);

        if (run == null) {
            throw new IllegalStateException("no build run for job key " + jobKey);
        }

        return run;
    }

    /** 실행 끝 뒤 제거 */
    public void remove(String jobKey) {

        runs
                .remove(jobKey);
    }

    /** 실행 하나의 요청, 시작 결과, 발행 번호와 export Step이 채우는 값 */
    public static final class BuildRun {

        private final BuildRequest request;
        private final BuildState state;
        private final Long expected;
        private ExportTarget target;
        private PackRecord pack;
        private ExportTarget succeeded;

        public BuildRun(
                BuildRequest request,
                BuildState state,
                Long expected
        ) {

            this.request = request;
            this.state = state;
            this.expected = expected;
        }

        public BuildRequest request() {

            return request;
        }

        public BuildState state() {

            return state;
        }

        public Long expected() {

            return expected;
        }

        public ExportTarget target() {

            return target;
        }

        public PackRecord pack() {

            return pack;
        }

        public ExportTarget succeeded() {

            return succeeded;
        }

        /** packWriteStep 결과 */
        public void packed(
                ExportTarget target,
                PackRecord pack
        ) {

            this.target = target;
            this.pack = pack;
        }

        /** markSucceededStep 뒤 다시 읽은 Build */
        public void marked(ExportTarget succeeded) {

            this.succeeded = succeeded;
        }
    }
}
