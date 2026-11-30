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

/** One-use PKCE handoff. Pixiv credentials stay on Pixiv's login page. */
@Component
public class PixivOAuthManager {
    private static final String STATE_PREFIX = "pixiv:oauth:state:";
    private static final String LOGIN_URL = "https://app-api.pixiv.net/web/v1/login";
    private static final String TOKEN_URL = "https://oauth.secure.pixiv.net/auth/token";
    private static final String CALLBACK_URL = "https://app-api.pixiv.net/web/v1/users/auth/pixiv/callback";
    private static final String CLIENT_ID = "MOBrBDS8blbauoSck0ZfDbtuzpyT";
    private static final String CLIENT_SECRET = "lsACyCD94FhDUtGTXi3QzcFE2uU1hqtDaKeqrdwj";
    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9_-]{8,512}");
    private static final int STATE_SECONDS = 300;

    private final SecureRandom random = new SecureRandom();
    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final OkHttpClient http;

    public PixivOAuthManager(StringRedisTemplate redis, ObjectMapper json,
                             @Value("${pixiv.cover-proxy:}") String proxyAddress,
                             @Value("${pixiv.cover-proxy-username:}") String proxyUser,
                             @Value("${pixiv.cover-proxy-password:}") String proxyPassword) {
        this.redis = redis;
        this.json = json;
        if (proxyAddress == null || proxyAddress.isBlank())
            throw new IllegalStateException("PIXIV_PROXY is required for Pixiv OAuth");
        URI proxy = URI.create(proxyAddress);
        if (!"http".equalsIgnoreCase(proxy.getScheme()) || proxy.getHost() == null || proxy.getPort() < 1)
            throw new IllegalArgumentException("PIXIV_PROXY must be an HTTP proxy URL");
        OkHttpClient.Builder builder = new OkHttpClient.Builder().callTimeout(Duration.ofSeconds(30))
                .proxy(new Proxy(Proxy.Type.HTTP, new InetSocketAddress(proxy.getHost(), proxy.getPort())));
        if (proxyUser != null && !proxyUser.isBlank()) builder.proxyAuthenticator((route, response) -> {
            if (response.request().header("Proxy-Authorization") != null) return null;
            return response.request().newBuilder().header("Proxy-Authorization",
                    Credentials.basic(proxyUser, proxyPassword == null ? "" : proxyPassword)).build();
        });
        this.http = builder.build();
    }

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
            throw new IllegalStateException("Could not start Pixiv authorization", error);
        }
    }

    public AuthorizedAccount complete(String state, String pastedCode) {
        if (state == null || !CODE.matcher(state).matches())
            throw new IllegalArgumentException("Invalid Pixiv authorization state");
        String stored = redis.opsForValue().getAndDelete(STATE_PREFIX + state);
        if (stored == null) throw new IllegalArgumentException("Pixiv authorization expired; start again");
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
                    throw new IllegalArgumentException("Pixiv rejected the authorization code; start again");
                JsonNode payload = json.readTree(response.body().bytes());
                JsonNode token = payload.has("response") ? payload.path("response") : payload;
                String refreshToken = token.path("refresh_token").asText("");
                if (refreshToken.isBlank()) throw new IllegalArgumentException("Pixiv did not return a refresh token");
                JsonNode user = token.path("user");
                return new AuthorizedAccount(authorization.accountId(), authorization.accountName(),
                        authorization.priority(), authorization.enabled(), refreshToken,
                        user.path("id").asText(""), user.path("name").asText(""));
            }
        } catch (IllegalArgumentException error) {
            throw error;
        } catch (Exception error) {
            throw new IllegalStateException("Pixiv authorization exchange failed", error);
        }
    }

    static String extractCode(String pasted) {
        if (pasted == null || pasted.isBlank() || pasted.length() > 2048)
            throw new IllegalArgumentException("Pixiv authorization code is missing");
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
        if (!CODE.matcher(value).matches()) throw new IllegalArgumentException("Invalid Pixiv authorization code");
        return value;
    }

    private String randomString() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    record AuthorizationState(String verifier, String accountName, int priority, boolean enabled,
                                      Long accountId) { }
    public record AuthorizedAccount(Long accountId, String accountName, int priority, boolean enabled,
                                    String refreshToken, String userId, String userName) { }
}
