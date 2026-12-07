package com.checker.model.vo;

/**
 * Pixiv 授权流程启动结果，返回前端跳转授权页所需的参数。
 *
 * @param state            OAuth 状态码，由服务端生成并校验，用于防止跨站请求伪造
 * @param loginUrl         引导用户登录 Pixiv 并授权的完整地址
 * @param expiresInSeconds 本次授权请求的有效期（秒）
 */
public record PixivOAuthStartView(String state, String loginUrl, int expiresInSeconds) { }
