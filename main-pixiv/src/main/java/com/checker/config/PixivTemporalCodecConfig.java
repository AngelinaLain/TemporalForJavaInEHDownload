package com.checker.config;

import io.temporal.common.converter.CodecDataConverter;
import io.temporal.common.converter.DataConverter;
import io.temporal.common.converter.DefaultDataConverter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * Pixiv Temporal 数据转换器配置，为 {@code WorkflowClient} 与 Worker 挂载加密载荷编解码器。
 */
@Configuration
public class PixivTemporalCodecConfig {
    /**
     * 构建带 Pixiv 载荷加密的 Temporal 数据转换器。
     *
     * @param masterKey 载荷加密主密钥，为空时编解码器会在启动阶段报错
     * @return 包装了 {@link PixivPayloadCodec} 的数据转换器
     */
    @Bean
    public DataConverter pixivDataConverter(@Value("${ai.config.master-key:}") String masterKey) {
        // String arguments remain compatible with the existing EH notification Activity.
        return new CodecDataConverter(DefaultDataConverter.newDefaultInstance(),
                List.of(new PixivPayloadCodec(masterKey)), true);
    }
}
