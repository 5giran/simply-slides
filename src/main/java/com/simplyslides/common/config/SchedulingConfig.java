package com.simplyslides.common.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 예약 작업(@Scheduled)을 켠다. 따로 끄지 않으면 켜져 있다.
 * 끄는 곳은 테스트 설정뿐이다(app.scheduling.enabled=false). 예약이 테스트 도중에 끼어들면 결과가 타이밍에 따라 달라져서,
 * 테스트는 작업을 직접 부른다.
 * 예약 작업은 Spring Boot가 만드는 스레드 하나(scheduling-1)에서 차례로 돈다. 요청 스레드나 이미지 처리 스레드를 쓰지 않는다.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "app.scheduling.enabled", matchIfMissing = true)
public class SchedulingConfig {

}
