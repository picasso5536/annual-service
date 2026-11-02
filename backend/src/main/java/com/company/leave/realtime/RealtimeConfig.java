package com.company.leave.realtime;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 데이터를 바꾸는 API 뒤에 실시간 신호. 로그인·로그아웃·비밀번호 찾기는 다른 사람 화면과 무관해 뺀다.
 * 엑셀 내보내기는 2026-10-30 POST 로 바뀌었지만(본문에 사유) 데이터를 바꾸지 않으므로, GET 이던 때처럼 신호를 보내지 않는다.
 */
@Configuration
public class RealtimeConfig implements WebMvcConfigurer {

    private final RealtimeHub hub;

    public RealtimeConfig(RealtimeHub hub) {
        this.hub = hub;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new RealtimeChangeInterceptor(hub))
                .addPathPatterns("/api/**")
                .excludePathPatterns("/api/auth/**", "/api/realtime",
                        "/api/reports/leave-usage/export", "/api/employees/export");
    }
}
