package com.simplyslides.deploy;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 앱이 본 클라이언트 IP를 그대로 돌려준다. NginxProxyTests가 IP 복원과 위조 무시를 확인할 때 쓴다.
 * src/test에만 있어서 운영 jar에는 들어가지 않는다.
 */
@RestController
class ClientIpTestController {

	@GetMapping("/test/client-ip")
	String clientIp(HttpServletRequest request) {
		return request.getRemoteAddr();
	}

}
