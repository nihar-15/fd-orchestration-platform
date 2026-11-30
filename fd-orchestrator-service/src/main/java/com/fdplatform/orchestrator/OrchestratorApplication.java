package com.fdplatform.orchestrator;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Customer facing Deposit Service.
 *
 * <p>Stateless by design: it owns no database, no cache and no in-memory
 * transaction map. The bank is the single source of truth, and a deterministic
 * transaction reference is what lets the service find its own past work there.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class OrchestratorApplication {

    public static void main(String[] args) {
        SpringApplication.run(OrchestratorApplication.class, args);
    }
}
