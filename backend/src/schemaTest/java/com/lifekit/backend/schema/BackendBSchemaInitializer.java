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
            if ("jdbc:tc:mysql:8.4:///handover".equals(url) || (url != null && url.equals(System.getenv("TEST_DB_URL")))) {
                environment.getPropertySources().addFirst(new MapPropertySource("backendBSchema",
                        Map.of("spring.flyway.locations", "classpath:db/migration,classpath:db/backend-b")));
            }
        });
    }
}
