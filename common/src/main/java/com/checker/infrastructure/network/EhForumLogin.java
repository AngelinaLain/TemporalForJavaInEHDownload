package com.checker.infrastructure.network;

import com.checker.config.EhNetworkConfig;
import okhttp3.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** 隔离登录表单和临时 Cookie，验证成功后再交给调用方。 */
final class EhForumLogin {
    private EhForumLogin() {}

    static EhNetworkConfig.Cookies login(EhRequestPool pool, String username, String password) throws IOException {
        if (username == null || username.isBlank() || password == null || password.isBlank())
            throw new IllegalArgumentException("请输入 EH 用户名和密码");
        Map<String, Cookie> jarCookies = new ConcurrentHashMap<>();
        CookieJar jar = new CookieJar() {
            @Override public void saveFromResponse(HttpUrl url, List<Cookie> cookies) {
                for (Cookie cookie : cookies) jarCookies.put(cookie.domain() + ":" + cookie.name(), cookie);
            }
            @Override public List<Cookie> loadForRequest(HttpUrl url) {
                return jarCookies.values().stream().filter(cookie -> cookie.matches(url)).toList();
            }
        };
        OkHttpClient loginClient = pool.pickAvailableClient().client.newBuilder().cookieJar(jar)
                .followRedirects(true).build();
        Request entry = new Request.Builder()
                .url("https://e-hentai.org/bounce_login.php?b=d&bt=1-1").get().build();
        String page;
        String pageUrl;
        try (Response response = loginClient.newCall(entry).execute()) {
            if (!response.isSuccessful() || response.body() == null) throw new IOException("EH 登录页不可用");
            page = response.body().string();
            pageUrl = response.request().url().toString();
        }
        Element form = Jsoup.parse(page, pageUrl).selectFirst("form:has(input[name=UserName]):has(input[name=PassWord])");
        if (form == null) throw new IOException("EH 登录表单不可用，请在浏览器完成站点验证后重试");
        String action = form.absUrl("action");
        HttpUrl destination = HttpUrl.parse(action.isBlank() ? pageUrl : action);
        if (destination == null || !"https".equals(destination.scheme()) ||
                !("forums.e-hentai.org".equals(destination.host()) || "e-hentai.org".equals(destination.host())))
            throw new IOException("EH 登录表单地址无效");
        Map<String, String> fields = new HashMap<>();
        for (Element input : form.select("input[name]")) fields.put(input.attr("name"), input.val());
        fields.put("UserName", username.trim());
        fields.put("PassWord", password);
        fields.put("CookieDate", "1");
        fields.putIfAbsent("bLogIn", "Log In");
        FormBody.Builder body = new FormBody.Builder();
        fields.forEach(body::add);
        try (Response response = loginClient.newCall(new Request.Builder().url(destination)
                .post(body.build()).build()).execute()) {
            if (!response.isSuccessful() || response.body() == null) throw new IOException("EH 登录请求失败");
            String result = response.body().string();
            if (result.contains("g-recaptcha-response") || result.contains("cf-turnstile"))
                throw new IOException("EH 要求验证码，请先在浏览器完成验证");
        }
        try (Response response = loginClient.newCall(new Request.Builder()
                .url("https://e-hentai.org/home.php").get().build()).execute()) {
            if (!response.isSuccessful()) throw new IOException("EH 登录验证失败");
        }
        List<Cookie> galleryCookies = jar.loadForRequest(HttpUrl.get("https://e-hentai.org/"));
        EhNetworkConfig.Cookies result = new EhNetworkConfig.Cookies();
        for (Cookie cookie : galleryCookies) {
            switch (cookie.name()) {
                case "ipb_member_id" -> result.setMemberId(cookie.value());
                case "ipb_pass_hash" -> result.setPassHash(cookie.value());
                case "sk" -> result.setSk(cookie.value());
                case "star" -> result.setStar(cookie.value());
                default -> { }
            }
        }
        if (!result.isConfigured()) throw new IOException("EH 未返回有效登录 Cookie，请检查账号密码或浏览器验证");
        return result;
    }
}
