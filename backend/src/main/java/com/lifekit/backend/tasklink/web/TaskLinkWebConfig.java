package com.lifekit.backend.tasklink.web;

import com.lifekit.backend.tasklink.service.TaskLinkCredential;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods = false)
public class TaskLinkWebConfig implements WebMvcConfigurer {

    public static final String CREDENTIAL = "taskLinkCredential";
    private static final String ROOT = "/api/v1/guest/request";

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HeaderInterceptor())
                .addPathPatterns(ROOT, ROOT + "/decision", ROOT + "/work", ROOT + "/records");
    }

    // 회원 SecurityContext와 분리한다. 컨트롤러는 @RequestAttribute(CREDENTIAL)로 전달받는다.
    static final class HeaderInterceptor implements HandlerInterceptor {
        @Override
        public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
            if ("OPTIONS".equals(request.getMethod())) {
                return true;
            }
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            var credential = TaskLinkCredential.fromHeaders(request.getHeaders(HttpHeaders.AUTHORIZATION));
            request.setAttribute(CREDENTIAL, credential);
            return true;
        }
    }
}
