package com.simplyslides;

import org.springframework.boot.SpringApplication;

public class TestSimplySlidesApplication {

	public static void main(String[] args) {
		SpringApplication.from(SimplySlidesApplication::main).with(TestcontainersConfiguration.class).run(args);
	}

}
