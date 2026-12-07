package com.checker.config;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.OncePerRequestFilter;
import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

/**
 * Pixiv 模块安全配置，复用 main-service 的管理员 JWT、凭据版本与 Redis 吊销列表。
 *
 * <p>除健康检查与 info 端点外，所有请求都要求 ADMIN 角色。</p>
 */
@Configuration
public class PixivSecurityConfig {
    /**
     * 构建 Pixiv 模块的安全过滤器链。
     *
     * @param http    Spring Security 配置入口
     * @param origins 允许的跨域来源，逗号分隔
     * @param secret  JWT 签名密钥，长度不得少于 32 个字符
     * @param admin   管理员用户名
     * @param jdbc    用于读取管理员凭据版本的 JDBC 模板
     * @param redis   用于校验 token 是否被吊销的 Redis 模板
     * @return 配置完成的过滤器链
     * @throws Exception 过滤器链构建失败时抛出
     */
    @Bean
    SecurityFilterChain pixivFilterChain(HttpSecurity http,
                                        @Value("${security.cors.allowed-origins}") String origins,
                                        @Value("${security.jwt.secret}") String secret,
                                        @Value("${security.admin.username}") String admin,
                                        JdbcTemplate jdbc, StringRedisTemplate redis) throws Exception {
        CorsConfiguration cors = new CorsConfiguration();
        cors.setAllowedOrigins(Arrays.stream(origins.split(",")).map(String::trim).toList());
        cors.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        cors.setAllowedHeaders(List.of("Authorization", "Content-Type"));
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", cors);
        http.cors(c -> c.configurationSource(source)).csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a.requestMatchers("/actuator/health", "/actuator/info").permitAll()
                        .anyRequest().hasRole("ADMIN"))
                .addFilterBefore(pixivAuthFilter(secret, admin, jdbc, redis), UsernamePasswordAuthenticationFilter.class)
                .exceptionHandling(e -> e.authenticationEntryPoint((request, response, exception) ->
                        response.sendError(HttpServletResponse.SC_UNAUTHORIZED)));
        return http.build();
    }

    /**
     * 创建解析管理员 JWT 的认证过滤器。
     *
     * @param secret JWT 签名密钥
     * @param admin  管理员用户名
     * @param jdbc   用于读取管理员凭据版本的 JDBC 模板
     * @param redis  用于校验 token 是否被吊销的 Redis 模板
     * @return 每个请求执行一次的认证过滤器
     * @throws IllegalStateException JWT 密钥长度不足或管理员用户名为空时抛出
     */
    private OncePerRequestFilter pixivAuthFilter(String secret, String admin,
                                                JdbcTemplate jdbc, StringRedisTemplate redis) {
        if (secret == null || secret.length() < 32 || admin == null || admin.isBlank())
            throw new IllegalStateException("必须配置 JWT_SECRET 与 ADMIN_USERNAME");
        SecretKey key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        return new OncePerRequestFilter() {
            /**
             * 校验请求中的管理员 JWT，合法时写入安全上下文。
             *
             * @param request  当前 HTTP 请求
             * @param response 当前 HTTP 响应
             * @param chain    过滤器链
             * @throws jakarta.servlet.ServletException Servlet 处理失败时抛出
             * @throws java.io.IOException              响应写入失败时抛出
             */
            @Override
            protected void doFilterInternal(jakarta.servlet.http.HttpServletRequest request,
                                            jakarta.servlet.http.HttpServletResponse response,
                                            jakarta.servlet.FilterChain chain)
                    throws jakarta.servlet.ServletException, java.io.IOException {
                String header = request.getHeader("Authorization");
                if (header != null && header.startsWith("Bearer ")) {
                    try {
                        Claims claims = Jwts.parser().verifyWith(key).build()
                                .parseSignedClaims(header.substring(7)).getPayload();
                        long version = claims.get("credentialVersion", Number.class) == null ? 0 :
                                claims.get("credentialVersion", Number.class).longValue();
                        List<Long> current = jdbc.query("SELECT credential_version FROM eh_admin_credentials WHERE username=?",
                                (row, index) -> row.getLong(1), admin);
                        Object roles = claims.get("roles");
                        boolean isAdmin = roles instanceof List<?> list &&
                                list.stream().anyMatch(role -> "ADMIN".equals(role) || "ROLE_ADMIN".equals(role));
                        if (admin.equals(claims.getSubject()) && isAdmin &&
                                version == (current.isEmpty() ? 0 : current.get(0)) &&
                                claims.getId() != null && !Boolean.TRUE.equals(redis.hasKey("eh:jwt:blacklist:" + claims.getId()))) {
                            var authentication = new UsernamePasswordAuthenticationToken(admin, null,
                                    List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
                            SecurityContextHolder.getContext().setAuthentication(authentication);
                        }
                    } catch (Exception invalid) {
                        SecurityContextHolder.clearContext();
                    }
                }
                chain.doFilter(request, response);
            }
        };
    }
}
