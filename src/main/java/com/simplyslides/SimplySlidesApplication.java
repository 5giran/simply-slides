package com.simplyslides;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
// @ConfigurationProperties가 붙은 설정 클래스(app.storage.*, app.image.*)를 찾아 등록한다.
@ConfigurationPropertiesScan
public class SimplySlidesApplication {

	public static void main(String[] args) {
		SpringApplication.run(SimplySlidesApplication.class, args);
	}

}
