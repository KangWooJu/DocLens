package io.github.kangwooju.doclens.mcp.update;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.github.kangwooju.doclens.mcp.update.dto.UpdateProperties;
import io.github.kangwooju.doclens.mcp.update.handler.PackSourceHandler;
import io.github.kangwooju.doclens.mcp.update.handler.ReleaseChannelHandler;
import io.github.kangwooju.doclens.mcp.update.handler.S3ManifestHandler;

/** Pack 갱신 설정 구성, 값은 프로세스 환경 변수에서만 읽음 */
@Configuration
public class PackUpdateConfiguration {

    // 프로세스 환경 변수 기준 갱신 설정
    @Bean
    UpdateProperties updateProperties() {

        return UpdateProperties
                .from(System
                        .getenv());
    }

    // 채널 URL이 있으면 공개 채널, 없으면 S3 버킷 Handler
    @Bean
    PackSourceHandler packSourceHandler(UpdateProperties updateProperties) {

        return updateProperties
                .channelUrl() != null
                        ? new ReleaseChannelHandler(updateProperties)
                        : new S3ManifestHandler(updateProperties);
    }
}
