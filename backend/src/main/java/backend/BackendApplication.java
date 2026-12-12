package backend;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * ============================================================================
 * @file: BackendApplication
 * @module: backend
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Spring Boot entry point. Component-scans backend and starts the embedded web server.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Starts the concierge backend.
 * ============================================================================
 */
@SpringBootApplication
public class BackendApplication {

    /**
     * ============================================================================
     * @function: main
     * @module: backend
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Boots the application context with the command-line arguments.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Turns the service on.
     * ============================================================================
     */
    public static void main(String[] args) {
        SpringApplication.run(BackendApplication.class, args);
    }
}
