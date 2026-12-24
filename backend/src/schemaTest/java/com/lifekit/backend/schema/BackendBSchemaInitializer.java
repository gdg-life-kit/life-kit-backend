package com.lifekit.backend.schema;

import java.util.Map;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;

public class BackendBSchemaInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        // DynamicPropertySource 적용 후 실제 URL로 구분한다. 기능별 컨테이너는 각자의 @Sql을 사용한다.
        context.addBeanFactoryPostProcessor(factory -> {
            var environment = context.getEnvironment();
            String url = environment.getProperty("spring.datasource.url");
            if (url == null) {
                return;
            }
            String locations;
            if ("jdbc:tc:mysql:8.4:///handover".equals(url) || url.equals(System.getenv("TEST_DB_URL"))) {
                if (environment.containsProperty("spring.flyway.url")) {
                    throw new IllegalStateException("통합 스키마는 테스트 데이터소스에만 적용할 수 있습니다.");
                }
                locations = "classpath:db/migration,classpath:db/backend-b";
            } else if (url.startsWith("jdbc:tc:")) {
                // #27·#40의 회원 테스트용 전역 설정이 별도 컨테이너의 @Sql과 충돌하지 않도록 한다.
                locations = "classpath:db/migration";
            } else {
                return;
            }
            environment.getPropertySources().addFirst(new MapPropertySource("backendBSchema",
                    Map.of("spring.flyway.locations", locations)));
        });
    }
}
