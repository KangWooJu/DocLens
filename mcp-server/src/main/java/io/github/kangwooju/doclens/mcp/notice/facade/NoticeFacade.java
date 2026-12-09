package io.github.kangwooju.doclens.mcp.notice.facade;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Component;

import io.github.kangwooju.doclens.mcp.notice.helper.NoticeMarkdownHelper;
import io.github.kangwooju.doclens.mcp.notice.repository.NoticeRepository;
import io.github.kangwooju.doclens.mcp.pack.dto.InstalledPack;
import io.github.kangwooju.doclens.mcp.pack.service.InstalledPackService;
import io.github.kangwooju.doclens.mcp.pack.store.InstalledPackStore.PackSnapshot;
import lombok.RequiredArgsConstructor;

/** 설치 Pack의 출처 기록 조회 Facade */
@Component
@RequiredArgsConstructor
public class NoticeFacade {

    private final InstalledPackService installedPackService;

    private final NoticeRepository noticeRepository;

    private final NoticeMarkdownHelper noticeMarkdownHelper;

    /** 공개된 스냅숏의 설치 Pack 전체, 공개 전이면 빈 목록 */
    public List<InstalledPack> installed() {

        return installedPackService
                .installed(installedPackService
                        .current());
    }

    /** packId와 buildId가 맞는 설치 Pack의 출처 기록 Markdown, 없거나 공개 전이면 빈 값 */
    public Optional<String> notices(
            String packId,
            String buildId
    ) throws SQLException {

        PackSnapshot snapshot = installedPackService
                .current();
        Optional<InstalledPack> found = installedPackService
                .installed(snapshot)
                .stream()
                .filter(pack -> pack
                        .packId()
                        .equals(packId))
                .filter(pack -> pack
                        .buildId()
                        .equals(buildId))
                .findFirst();

        if (found
                .isEmpty()) {
            return Optional
                    .empty();
        }

        InstalledPack pack = found
                .get();
        Map<String, String> meta = snapshot
                .read(
                        pack,
                        noticeRepository::find
                );

        return Optional
                .of(noticeMarkdownHelper
                        .render(
                                pack,
                                meta
                        ));
    }
}
