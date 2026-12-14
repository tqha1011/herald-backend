package io.github.tqha1011.herald_backend;

import org.springframework.boot.SpringApplication;

public class TestHeraldBackendApplication {

	public static void main(String[] args) {
		SpringApplication.from(HeraldBackendApplication::main).with(TestcontainersConfiguration.class).run(args);
	}

}
