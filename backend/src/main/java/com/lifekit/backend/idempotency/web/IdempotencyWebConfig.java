package com.lifekit.backend.idempotency.web;

import com.lifekit.backend.idempotency.service.IdempotencyHeader;
import java.util.List;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.MethodParameter;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods = false)
public class IdempotencyWebConfig implements WebMvcConfigurer {

    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        resolvers.add(new HeaderResolver());
    }

    // HAND-02, HAND-05, LINK-04에서만 이 타입을 선언한다. 다른 API에는 키를 요구하지 않는다.
    private static final class HeaderResolver implements HandlerMethodArgumentResolver {
        @Override
        public boolean supportsParameter(MethodParameter parameter) {
            return parameter.getParameterType() == IdempotencyHeader.class;
        }

        @Override
        public IdempotencyHeader resolveArgument(MethodParameter parameter, ModelAndViewContainer container,
                                                 NativeWebRequest request, WebDataBinderFactory binder) {
            return IdempotencyHeader.from(request.getHeaderValues("Idempotency-Key"));
        }
    }
}
