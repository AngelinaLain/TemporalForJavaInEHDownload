package com.checker.shared;

import lombok.Getter;

/**
 * 统一接口返回的常用业务状态码和中文提示，供成功、校验失败和权限错误等场景复用。
 */
@Getter
public enum ResultCode {
    /** 操作成功。 */
    SUCCESS(200, "操作成功"),
    /** 系统繁忙或未分类的内部错误。 */
    ERROR(500, "系统繁忙"),
    /** 请求参数校验失败。 */
    VALIDATE_FAILED(400, "参数校验失败"),
    /** 未登录或 Token 已过期。 */
    UNAUTHORIZED(401, "暂未登录或Token已经过期"),
    /** 已登录但没有相关权限。 */
    FORBIDDEN(403, "没有相关权限");

    private final Integer code;
    private final String msg;

    ResultCode(Integer code, String msg) {
        this.code = code;
        this.msg = msg;
    }
}
