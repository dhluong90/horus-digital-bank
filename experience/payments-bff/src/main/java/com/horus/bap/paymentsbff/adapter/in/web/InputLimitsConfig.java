package com.horus.bap.paymentsbff.adapter.in.web;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Registers {@link InputLimits} on the channel API. */
@Configuration
class InputLimitsConfig implements WebMvcConfigurer {

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new InputLimits()).addPathPatterns("/v1/**");
    }
}
