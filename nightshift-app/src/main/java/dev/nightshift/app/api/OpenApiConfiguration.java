package dev.nightshift.app.api;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Title and introduction of the API documentation at {@code /swagger-ui.html}. */
@Configuration(proxyBeanMethods = false)
class OpenApiConfiguration {

    @Bean
    OpenAPI nightshiftApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Nightshift")
                        .version("v1")
                        .description("Runs the end-of-day jobs and shows their results. Errors are described by problem"
                                + " details (RFC 9457)."));
    }
}
