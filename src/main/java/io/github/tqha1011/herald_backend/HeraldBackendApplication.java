package io.github.tqha1011.herald_backend;

import io.github.tqha1011.herald_backend.provider.ProviderProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@ConfigurationPropertiesScan
public class HeraldBackendApplication {

	public static void main(String[] args) {
		SpringApplication.run(HeraldBackendApplication.class, args);
	}

}
