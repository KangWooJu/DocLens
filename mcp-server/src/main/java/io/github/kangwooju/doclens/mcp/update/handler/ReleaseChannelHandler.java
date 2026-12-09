package io.github.kangwooju.doclens.mcp.update.handler;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;

import io.github.kangwooju.doclens.mcp.update.dto.S3Reply;
import io.github.kangwooju.doclens.mcp.update.dto.UpdateProperties;
import io.github.kangwooju.doclens.mcp.update.exception.PackUpdateException;
import io.github.kangwooju.doclens.mcp.update.type.UpdateFailure;

/**
 * GitHub Release 공개 채널 GET 하나를 응답 코드로 바꾸는 Handler, 자격 없음, JDK HttpURLConnection만
 * object key를 pack-<packId> Release 자산 URL로 바꾸고, 리다이렉트는 https 한 단계만 고정 자산 호스트로 따름
 */
public class ReleaseChannelHandler implements PackSourceHandler {

    /** 채널 URL의 호스트 */
    public static final String CHANNEL_HOST = "github.com";

    /** 리다이렉트로 따를 수 있는 Release 자산 호스트 */
    public static final Set<String> ASSET_HOSTS = Set
            .of(
                    "release-assets.githubusercontent.com",
                    "objects.githubusercontent.com"
            );

    private static final Set<Integer> REDIRECTS = Set
            .of(
                    301,
                    302,
                    303,
                    307,
                    308
            );

    private final UpdateProperties updateProperties;

    private final String channelHost;

    private final Set<String> assetHosts;

    /** 고정 호스트를 쓰는 Handler */
    public ReleaseChannelHandler(UpdateProperties updateProperties) {

        this(
                updateProperties,
                CHANNEL_HOST,
                ASSET_HOSTS
        );
    }

    // 시험 서버 호스트를 쓰는 Handler
    ReleaseChannelHandler(
            UpdateProperties updateProperties,
            String channelHost,
            Set<String> assetHosts
    ) {

        this.updateProperties = updateProperties;
        this.channelHost = channelHost;
        this.assetHosts = Set
                .copyOf(assetHosts);
    }

    /** Release 자산 GET, 404는 NoSuchKey, 그 밖의 오류 응답은 상태 코드만 */
    @Override
    public S3Reply get(
            String key,
            OutputStream sink,
            long maxBytes,
            long deadlineNanos
    ) {

        URI source = URI
                .create(channel() + "/" + asset(key));
        HttpURLConnection connection = null;

        try {
            connection = open(
                    source,
                    deadlineNanos
            );

            if (REDIRECTS
                    .contains(connection
                            .getResponseCode())) {
                URI target = target(
                        source,
                        connection
                                .getHeaderField("Location")
                );
                connection
                        .disconnect();
                connection = open(
                        target,
                        deadlineNanos
                );

                if (REDIRECTS
                        .contains(connection
                                .getResponseCode())) {
                    throw new PackUpdateException(
                            UpdateFailure.REDIRECT_REFUSED,
                            key + " redirected more than once"
                    );
                }
            }

            int status = connection
                    .getResponseCode();

            if (status == 404) {
                return new S3Reply(
                        404,
                        "NoSuchKey"
                );
            }

            if (status != 200) {
                return new S3Reply(
                        status,
                        null
                );
            }

            HttpURLConnection reading = connection;

            try (InputStream body = connection
                    .getInputStream()) {
                PackSourceHandler
                        .copy(
                                body,
                                reading::disconnect,
                                sink,
                                maxBytes,
                                deadlineNanos,
                                key
                        );
            }

            return S3Reply
                    .ok();
        } catch (SocketTimeoutException exception) {
            throw new PackUpdateException(
                    UpdateFailure.TIMEOUT,
                    "channel call timed out: " + key,
                    exception
            );
        } catch (IOException exception) {
            throw new PackUpdateException(
                    UpdateFailure.S3_ERROR,
                    "channel get failed: " + key,
                    exception
            );
        } finally {
            if (connection != null) {
                connection
                        .disconnect();
            }
        }
    }

    /** 닫을 연결 없음 */
    @Override
    public void close() {
    }

    // 검사한 채널 URL, https와 채널 호스트만, S3 버킷과 함께 주거나 잘못된 상한이면 CONFIG_INVALID
    private URI channel() {

        if (updateProperties
                .update()
                .invalidValue() != null) {
            throw invalid("DOCLENS_UPDATE_TIMEOUT is not a positive duration: " + updateProperties
                    .update()
                    .invalidValue());
        }

        if (updateProperties
                .s3()
                .enabled()) {
            throw invalid("set DOCLENS_CHANNEL_URL or DOCLENS_S3_BUCKET, not both");
        }

        URI channel;

        try {
            channel = new URI(updateProperties
                    .channelUrl());
        } catch (URISyntaxException exception) {
            throw invalid("DOCLENS_CHANNEL_URL is not a valid URI");
        }

        if (!"https"
                .equals(channel
                        .getScheme())
                || !channelHost
                        .equals(host(channel))
                || channel
                        .getRawUserInfo() != null
                || channel
                        .getRawQuery() != null
                || channel
                        .getRawFragment() != null) {
            throw invalid("DOCLENS_CHANNEL_URL must be https://" + channelHost + "/<owner>/<repo>/releases/download");
        }

        return channel;
    }

    // 리다이렉트 대상, https이고 자산 호스트일 때만
    private URI target(
            URI source,
            String location
    ) {

        URI target;

        try {
            target = location == null
                    ? null
                    : source
                            .resolve(location);
        } catch (IllegalArgumentException exception) {
            target = null;
        }

        if (target == null || !"https"
                .equals(target
                        .getScheme())
                || !assetHosts
                        .contains(host(target))) {
            throw new PackUpdateException(
                    UpdateFailure.REDIRECT_REFUSED,
                    source
                            .getPath() + " redirected to a refused location " + (target == null
                                    ? "(none)"
                                    : target
                                            .getScheme() + "://" + target
                                                    .getHost())
            );
        }

        return target;
    }

    // 자동 리다이렉트 끄고 소켓 상한을 건 연결, 남은 시간이 없으면 TIMEOUT
    private static HttpURLConnection open(
            URI uri,
            long deadlineNanos
    ) throws IOException {

        Duration timeout = PackSourceHandler
                .callTimeout(deadlineNanos);
        int millis = (int) Math
                .max(
                        1,
                        Math
                                .min(
                                        SOCKET_TIMEOUT
                                                .toMillis(),
                                        timeout
                                                .toMillis()
                                )
                );
        HttpURLConnection connection = (HttpURLConnection) uri
                .toURL()
                .openConnection();

        connection
                .setInstanceFollowRedirects(false);
        connection
                .setConnectTimeout(millis);
        connection
                .setReadTimeout(millis);

        return connection;
    }

    // packs/<packId>/publications/<n>.json은 pack-<packId>/publication-<n>.json, packs/<packId>/<buildId>/<hex>.pack은 pack-<packId>/<buildId>.<hex>.pack
    private static String asset(String key) {

        String[] parts = key
                .split("/");

        if (parts.length != 4 || !"packs"
                .equals(parts[0])) {
            throw new IllegalArgumentException("not a pack object key: " + key);
        }

        String name = "publications"
                .equals(parts[2])
                        ? "publication-" + parts[3]
                        : parts[2] + "." + parts[3];

        return "pack-" + parts[1] + "/" + name;
    }

    // 소문자 호스트, 없으면 빈 문자열
    private static String host(URI uri) {

        return uri
                .getHost() == null
                        ? ""
                        : uri
                                .getHost()
                                .toLowerCase(Locale.ROOT);
    }

    // 설정 오류
    private static PackUpdateException invalid(String message) {

        return new PackUpdateException(
                UpdateFailure.CONFIG_INVALID,
                message
        );
    }
}
