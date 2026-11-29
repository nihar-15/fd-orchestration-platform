package com.fdplatform.banksimulator.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI bankSimulatorOpenAPI() {
        return new OpenAPI()
                .info(new Info()
                        .title("Fixed Deposit Bank Simulator API")
                        .description("""
                                Mock banking API used by the FD Orchestration Platform.

                                Supports FD creation, transaction status lookup,
                                duplicate transaction simulation, business rejection,
                                bank downtime and delayed responses.
                                """)
                        .version("1.0.0")
                        .contact(new Contact()
                                .name("FD Platform Team")));
    }
}
