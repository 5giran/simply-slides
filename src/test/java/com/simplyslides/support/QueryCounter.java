package com.simplyslides.support;

import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;

import com.simplyslides.slide.Slide;

import jakarta.persistence.EntityManagerFactory;

/**
 * 요청 하나가 DB에 보낸 SQL 문장 수를 센다(Hibernate 통계).
 * 앱의 모든 SQL은 Hibernate를 거친다. 테스트 준비용 JdbcTemplate 쿼리는 세지 않는다.
 */
public class QueryCounter {

	private final Statistics statistics;

	public QueryCounter(EntityManagerFactory entityManagerFactory) {
		this.statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
		this.statistics.setStatisticsEnabled(true);
	}

	public void reset() {
		statistics.clear();
	}

	/** reset() 뒤에 실행된 SQL 문장 수. */
	public long statements() {
		return statistics.getPrepareStatementCount();
	}

	/** reset() 뒤에 DB에서 읽어 온 슬라이드 수. */
	public long slidesLoaded() {
		return statistics.getEntityStatistics(Slide.class.getName()).getLoadCount();
	}

}
