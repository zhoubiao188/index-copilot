package com.example.indexcopilot;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class IndexCopilotApplication {

    public static void main(String[] args) {
        SpringApplication.run(IndexCopilotApplication.class, args);
    }
}
