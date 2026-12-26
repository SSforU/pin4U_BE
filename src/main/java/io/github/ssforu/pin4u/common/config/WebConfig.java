package io.github.ssforu.pin4u.common.config;

import io.github.ssforu.pin4u.common.resolver.LoginUserArgumentResolver;
import java.util.Arrays;
import java.util.List;
import org.apache.catalina.filters.RateLimitFilter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final LoginUserArgumentResolver loginUserArgumentResolver;

    @Value("${app.cors.allowed-origins:http://localhost:5173,https://localhost:5173,http://localhost:5175,https://localhost:5175,https://pin4-u-fe.vercel.app,https://ss4u-pin4u.store,https://www.ss4u-pin4u.store}")
    private String[] allowedOrigins;

    public WebConfig(LoginUserArgumentResolver loginUserArgumentResolver) { // 생성자 주입 추가
        this.loginUserArgumentResolver = loginUserArgumentResolver;
    }

    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        resolvers.add(loginUserArgumentResolver);
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        if (Arrays.stream(allowedOrigins).anyMatch(origin -> origin.contains("*"))) {
            throw new IllegalArgumentException("CORS requires exact origins");
        }
        registry.addMapping("/**")
                .allowedOrigins(allowedOrigins)
                .allowedMethods("GET","POST","PUT","DELETE","PATCH","OPTIONS")
                .allowedHeaders("*")
                .allowCredentials(true);
        // 필요 시: .exposedHeaders("X-Request-Id");
    }

    /** GID 쿠키 필터를 가장 먼저 실행 */
    @Bean
    FilterRegistrationBean<GidCookieFilter> gidFilter(GidCookieFilter filter) {
        FilterRegistrationBean<GidCookieFilter> b = new FilterRegistrationBean<>(filter);
        b.setOrder(1);
        b.addUrlPatterns("/*");
        return b;
    }

    /** (옵션) 레이트리밋: 필요한 환경에서만 ON */
    @Bean
    @ConditionalOnClass(RateLimitFilter.class)
    @ConditionalOnProperty(prefix = "app.ratelimit", name = "enabled", havingValue = "true")
    FilterRegistrationBean<RateLimitFilter> rlFilter() {
        RateLimitFilter f = new RateLimitFilter();
        FilterRegistrationBean<RateLimitFilter> b = new FilterRegistrationBean<>(f);
        b.setOrder(2);
        b.addUrlPatterns("/*");
        return b;
    }
}
