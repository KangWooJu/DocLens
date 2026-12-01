package io.github.kangwooju.doclens.mcp.update.facade;

import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.mcp.pack.service.InstalledPackService;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore.PackSnapshot;
import lombok.RequiredArgsConstructor;

/**
 * 시작 시 Pack 갱신 Facade
 * 지금은 로컬 훑기 뒤 스냅숏 공개만, 원격 확인과 설치는 아직 없음
 */
@Component
@RequiredArgsConstructor
public class PackUpdateFacade {

    private final InstalledPackService installedPackService;

    /** 로컬 훑기와 스냅숏 한 번 공개, 공개 실패 시 스냅숏 닫기 */
    public void update() {

        PackSnapshot snapshot = installedPackService
                .scan();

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
