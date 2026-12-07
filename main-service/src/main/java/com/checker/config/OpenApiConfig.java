package com.checker.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 配置接口文档的项目说明和登录令牌认证方式，方便在文档页面调试受保护接口。
 */
@Configuration
public class OpenApiConfig {

    /** 接口文档中登录令牌认证方案在组件内的名称。 */
    private static final String BEARER_AUTH = "BearerAuth";

    /**
     * 生成接口文档的基础信息，并声明请求头中使用的 JWT 认证方式。
     *
     * @return 带基础信息与 JWT 认证声明的接口文档定义
     */
    @Bean
    public OpenAPI galleryImportOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("图库导入服务 API")
                        .description("图库抓取、导入、去重、归档同步及 AI 配置的后端接口文档。")
                        .version("v1"))
                .components(new Components().addSecuritySchemes(BEARER_AUTH,
                        new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT")
                                .description("除登录接口外，请填写 JWT 访问令牌。")))
                .addSecurityItem(new SecurityRequirement().addList(BEARER_AUTH));
    }
}
