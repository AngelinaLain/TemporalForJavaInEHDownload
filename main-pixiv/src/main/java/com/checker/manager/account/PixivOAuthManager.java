package com.checker.manager.account;

import com.checker.model.dto.PixivOAuthStartRequest;
import com.checker.model.vo.PixivOAuthStartView;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.Credentials;
import okhttp3.FormBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.regex.Pattern;

/**
 * Pixiv OAuth（PKCE）授权管理器，负责发起授权并用回调码换取 refresh token。
 *
 * <p>授权状态一次性存放在 Redis 中；Pixiv 账号密码始终只提交给 Pixiv 登录页，不经过本服务。</p>
 */
@Component
public class PixivOAuthManager {
    /** Redis 中授权状态键的前缀。 */
    private static final String STATE_PREFIX = "pixiv:oauth:state:";
    /** Pixiv 登录页地址。 */
    private static final String LOGIN_URL = "https://app-api.pixiv.net/web/v1/login";
    /** Pixiv token 交换地址。 */
    private static final String TOKEN_URL = "https://oauth.secure.pixiv.net/auth/token";
    /** Pixiv 授权回调地址。 */
    private static final String CALLBACK_URL = "https://app-api.pixiv.net/web/v1/users/auth/pixiv/callback";
    /** Pixiv OAuth 客户端 ID。 */
    private static final String CLIENT_ID = "MOBrBDS8blbauoSck0ZfDbtuzpyT";
    /** Pixiv OAuth 客户端密钥。 */
    private static final String CLIENT_SECRET = "lsACyCD94FhDUtGTXi3QzcFE2uU1hqtDaKeqrdwj";
    /** 授权码格式校验规则。 */
    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9_-]{8,512}");
    /** 授权状态在 Redis 中的有效期（秒）。 */
    private static final int STATE_SECONDS = 300;

    /** PKCE code verifier 的随机源。 */
    private final SecureRandom random = new SecureRandom();
    /** 授权状态的 Redis 存储。 */
    private final StringRedisTemplate redis;
    /** JSON 序列化器。 */
    private final ObjectMapper json;
    /** 强制走代理的 HTTP 客户端。 */
    private final OkHttpClient http;

    /**
     * 构造 OAuth 管理器，并装配强制走代理的 HTTP 客户端。
     *
     * @param redis         授权状态的 Redis 存储
     * @param json          JSON 序列化器
     * @param proxyAddress  HTTP 代理地址，必填
     * @param proxyUser     代理用户名，可为空
     * @param proxyPassword 代理密码，可为空
     * @throws IllegalStateException    代理地址缺失时抛出
     * @throws IllegalArgumentException 代理地址不是合法的 HTTP 代理 URL 时抛出
     */
    public PixivOAuthManager(StringRedisTemplate redis, ObjectMapper json,
                             @Value("${pixiv.cover-proxy:}") String proxyAddress,
                             @Value("${pixiv.cover-proxy-username:}") String proxyUser,
                             @Value("${pixiv.cover-proxy-password:}") String proxyPassword) {
        this.redis = redis;
        this.json = json;
        if (proxyAddress == null || proxyAddress.isBlank())
            throw new IllegalStateException("Pixiv OAuth 必须配置 PIXIV_PROXY");
        URI proxy = URI.create(proxyAddress);
        if (!"http".equalsIgnoreCase(proxy.getScheme()) || proxy.getHost() == null || proxy.getPort() < 1)
            throw new IllegalArgumentException("PIXIV_PROXY 必须是 HTTP 代理 URL");
        OkHttpClient.Builder builder = new OkHttpClient.Builder().callTimeout(Duration.ofSeconds(30))
                .proxy(new Proxy(Proxy.Type.HTTP, new InetSocketAddress(proxy.getHost(), proxy.getPort())));
        if (proxyUser != null && !proxyUser.isBlank()) builder.proxyAuthenticator((route, response) -> {
            if (response.request().header("Proxy-Authorization") != null) return null;
            return response.request().newBuilder().header("Proxy-Authorization",
                    Credentials.basic(proxyUser, proxyPassword == null ? "" : proxyPassword)).build();
        });
        this.http = builder.build();
    }

    /**
     * 生成 PKCE verifier 与 state，返回 Pixiv 授权页地址。
     *
     * @param request 授权发起参数，含账号名称、优先级与启用状态
     * @return 含 state、授权 URL 与有效期秒数的视图
     * @throws IllegalStateException 生成或暂存授权参数失败时抛出
     */
    public PixivOAuthStartView start(PixivOAuthStartRequest request) {
        String verifier = randomString();
        String state = randomString();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
            AuthorizationState stored = new AuthorizationState(verifier, request.accountName().trim(),
                    request.priority() == null ? 10 : request.priority(),
                    request.enabled() == null || request.enabled(), request.accountId());
            redis.opsForValue().set(STATE_PREFIX + state, json.writeValueAsString(stored), Duration.ofSeconds(STATE_SECONDS));
            String url = LOGIN_URL + "?code_challenge=" + challenge
                    + "&code_challenge_method=S256&client=pixiv-android";
            return new PixivOAuthStartView(state, url, STATE_SECONDS);
        } catch (Exception error) {
            throw new IllegalStateException("无法发起 Pixiv 授权", error);
        }
    }

    /**
     * 用回调地址中的授权码换取 refresh token，并解析 Pixiv 用户信息。
     *
     * @param state      发起授权时返回的 state
     * @param pastedCode 用户粘贴的回调地址或授权码
     * @return 已授权的账号信息
     * @throws IllegalArgumentException state 非法或过期、授权码非法、Pixiv 拒绝授权或未返回 token 时抛出
     * @throws IllegalStateException    与 Pixiv 交换 token 失败时抛出
     */
    public AuthorizedAccount complete(String state, String pastedCode) {
        if (state == null || !CODE.matcher(state).matches())
            throw new IllegalArgumentException("Pixiv 授权 state 无效");
        String stored = redis.opsForValue().getAndDelete(STATE_PREFIX + state);
        if (stored == null) throw new IllegalArgumentException("Pixiv 授权已过期，请重新发起");
        try {
            AuthorizationState authorization = json.readValue(stored, AuthorizationState.class);
            String code = extractCode(pastedCode);
            FormBody form = new FormBody.Builder()
                    .add("client_id", CLIENT_ID).add("client_secret", CLIENT_SECRET)
                    .add("grant_type", "authorization_code")
                    .add("code", code).add("code_verifier", authorization.verifier())
                    .add("redirect_uri", CALLBACK_URL).add("include_policy", "true").build();
            Request request = new Request.Builder().url(TOKEN_URL)
                    .header("User-Agent", "PixivIOSApp/7.13.3 (iOS 14.6; iPhone13,2)")
                    .header("App-OS", "ios").header("App-OS-Version", "14.6")
                    .post(form).build();
            try (Response response = http.newCall(request).execute()) {
                if (!response.isSuccessful() || response.body() == null)
                    throw new IllegalArgumentException("Pixiv 拒绝了授权码，请重新发起");
                JsonNode payload = json.readTree(response.body().bytes());
                JsonNode token = payload.has("response") ? payload.path("response") : payload;
                String refreshToken = token.path("refresh_token").asText("");
                if (refreshToken.isBlank()) throw new IllegalArgumentException("Pixiv 未返回 refresh token");
                JsonNode user = token.path("user");
                return new AuthorizedAccount(authorization.accountId(), authorization.accountName(),
                        authorization.priority(), authorization.enabled(), refreshToken,
                        user.path("id").asText(""), user.path("name").asText(""));
            }
        } catch (IllegalArgumentException error) {
            throw error;
        } catch (Exception error) {
            throw new IllegalStateException("Pixiv 授权换取 token 失败", error);
        }
    }

    /**
     * 从用户粘贴的整段回调地址或纯授权码中提取 code。
     *
     * @param pasted 用户粘贴的内容
     * @return 校验通过的授权码
     * @throws IllegalArgumentException 内容缺失、过长或不符合授权码格式时抛出
     */
    static String extractCode(String pasted) {
        if (pasted == null || pasted.isBlank() || pasted.length() > 2048)
            throw new IllegalArgumentException("缺少 Pixiv 授权码");
        String value = pasted.trim();
        if (value.contains("?")) value = value.substring(value.indexOf('?') + 1);
        if (value.contains("=")) {
            String code = null;
            for (String item : value.split("&")) {
                String[] pair = item.split("=", 2);
                if (pair.length == 2 && pair[0].equals("code")) {
                    code = URLDecoder.decode(pair[1], StandardCharsets.UTF_8);
                    break;
                }
            }
            value = code == null ? "" : code;
        }
        if (!CODE.matcher(value).matches()) throw new IllegalArgumentException("Pixiv 授权码无效");
        return value;
    }

    private String randomString() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * Redis 中暂存的一次性授权状态。
     *
     * @param verifier    PKCE code verifier
     * @param accountName 账号名称
     * @param priority    选取优先级
     * @param enabled     是否启用
     * @param accountId   待更新的账号 ID，为 {@code null} 表示新建
     */
    record AuthorizationState(String verifier, String accountName, int priority, boolean enabled,
                                      Long accountId) { }
    /**
     * 授权成功后的账号信息。
     *
     * @param accountId    账号 ID，为 {@code null} 表示新建
     * @param accountName  账号名称
     * @param priority     选取优先级
     * @param enabled      是否启用
     * @param refreshToken Pixiv refresh token
     * @param userId       Pixiv 用户 ID，可能为空串
     * @param userName     Pixiv 用户名，可能为空串
     */
    public record AuthorizedAccount(Long accountId, String accountName, int priority, boolean enabled,
                                    String refreshToken, String userId, String userName) { }
}
