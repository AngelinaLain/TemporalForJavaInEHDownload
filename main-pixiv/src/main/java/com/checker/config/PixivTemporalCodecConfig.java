package com.checker.config;

import io.temporal.common.converter.CodecDataConverter;
import io.temporal.common.converter.DataConverter;
import io.temporal.common.converter.DefaultDataConverter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

@Configuration
public class PixivTemporalCodecConfig {
    @Bean
    public DataConverter pixivDataConverter(@Value("${ai.config.master-key:}") String masterKey) {
        // String arguments remain compatible with the existing EH notification Activity.
        return new CodecDataConverter(DefaultDataConverter.newDefaultInstance(),
                List.of(new PixivPayloadCodec(masterKey)), true);
    }
}
