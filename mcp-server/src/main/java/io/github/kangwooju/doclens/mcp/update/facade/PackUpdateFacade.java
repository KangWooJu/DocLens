package io.github.kangwooju.doclens.mcp.update.facade;

import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.mcp.pack.service.InstalledPackService;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore.PackSnapshot;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 시작 시 Pack 갱신 Facade
 * 지금은 로컬 훑기 뒤 스냅숏 공개만, 원격 확인과 설치는 아직 없음
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PackUpdateFacade {

    private final InstalledPackService installedPackService;

    /** 로컬 훑기와 스냅숏 한 번 공개, 훑기 실패 시 빈 스냅숏 공개, 공개 실패 시 스냅숏 닫기 */
    public void update() {

        PackSnapshot snapshot;

        try {
            snapshot = installedPackService
                    .scan();
        } catch (RuntimeException exception) {
            log
                    .error(
                            "pack scan failed, publishing an empty snapshot",
                            exception
                    );
            snapshot = PackSnapshot
                    .empty();
        }

        try {
            installedPackService
                    .publish(snapshot);
        } catch (RuntimeException exception) {
            snapshot
                    .close();

            throw exception;
        }
    }
}
