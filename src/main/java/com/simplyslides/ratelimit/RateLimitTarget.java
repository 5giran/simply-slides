package com.simplyslides.ratelimit;

/**
 * IP별 요청 횟수를 세는 대상(docs/acceptance.md 0절 "IP별 요청 횟수").
 * 대상을 더하려면: 여기에 이름을 더하고, application.properties에 횟수를 적고, 컨트롤러 메서드에 @RateLimited를 붙인다.
 * 횟수를 적지 않으면 앱이 뜨지 않는다(RateLimitProperties).
 */
public enum RateLimitTarget {

	DECK_CREATE, UPLOAD_URL, STOCK_SEARCH, STOCK_IMPORT, PDF, URL_IMPORT

}
