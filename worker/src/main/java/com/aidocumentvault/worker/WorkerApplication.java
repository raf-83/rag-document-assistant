package com.aidocumentvault.worker;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

@SpringBootApplication(scanBasePackages = "com.aidocumentvault")
@ConfigurationPropertiesScan("com.aidocumentvault.backend")
@EntityScan("com.aidocumentvault.backend")
@EnableJpaRepositories("com.aidocumentvault.backend")
public class WorkerApplication {

    public static void main(String[] args) {
        SpringApplication.run(WorkerApplication.class, args);
    }
}
