package io.github.kangwooju.doclens.mcp.update.store;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.mcp.global.cache.CacheDirectory;
import io.github.kangwooju.doclens.mcp.update.dto.UpdateState;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** update-state.json 읽기와 원자 쓰기, 잠금을 쥔 프로세스만 쓰기 */
@Slf4j
@Component
@RequiredArgsConstructor
public class UpdateStateStore {

    private static final JsonMapper JSON_MAPPER = JsonMapper
            .builder()
            .build();

    private final CacheDirectory cacheDirectory;

    private final PackInstallStore packInstallStore;

    /** 지난 갱신 기록, 없거나 읽지 못하면 빈 기록 */
    public UpdateState read() {

        Path file = cacheDirectory
                .updateState();

        if (!Files
                .isRegularFile(
                        file,
                        LinkOption.NOFOLLOW_LINKS
                )) {
            return new UpdateState(null);
        }

        try {
            return JSON_MAPPER
                    .readValue(
                            Files
                                    .readAllBytes(file),
                            UpdateState.class
                    );
        } catch (IOException | JacksonException exception) {
            log
                    .warn(
                            "cannot read {}: {}",
                            file,
                            exception
                                    .getClass()
                                    .getName()
                    );

            return new UpdateState(null);
        }
    }

    /** 링크를 거부하는 tmp 임시 파일에 쓴 뒤 update-state.json으로 원자 이동, 실패하면 WRITE_FAILED 또는 PATH_REFUSED */
    public void write(UpdateState state) {

        packInstallStore
                .writeAtomically(
                        cacheDirectory
                                .updateState(),
                        JSON_MAPPER
                                .writeValueAsBytes(state)
                );
    }
}
