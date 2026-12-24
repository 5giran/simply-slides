package com.simplyslides.pdf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.simplyslides.deck.DeckRepository;

import software.amazon.awssdk.core.exception.SdkClientException;

/**
 * 저장소가 안 될 때의 동작. 실제 저장소를 실패시키기 어려워서 가짜 저장소로 확인한다(Spring과 컨테이너 없이 돈다).
 */
class PdfFileCleanupJobTests {

	PdfStorage storage = mock(PdfStorage.class);

	DeckRepository decks = mock(DeckRepository.class);

	PdfFileCleanupJob job = new PdfFileCleanupJob(storage, decks,
			new PdfFileCleanupProperties(true, 3, Duration.ofMinutes(1)));

	@Test
	void 저장소_삭제가_실패하면_그_실행을_멈추고_다음_실행은_같은_곳부터_다시_읽는다() {
		// 세 파일 모두 덱이 없다(findExistingIds가 빈 목록을 준다).
		when(storage.listKeys(any(), anyInt())).thenReturn(List.of("pdfs/1/1.pdf", "pdfs/2/1.pdf", "pdfs/3/1.pdf"));
		doThrow(SdkClientException.create("저장소에 닿지 못했다")).when(storage).delete("pdfs/2/1.pdf");

		int removed = job.run();

		// 첫 파일은 지웠고, 둘째에서 실패해 셋째는 시도하지 않았다. 예외가 예약 스레드로 나가지 않는다.
		assertThat(removed).isEqualTo(1);
		verify(storage, never()).delete("pdfs/3/1.pdf");

		job.run();

		// 읽던 곳을 옮기지 않았다. 두 번 모두 처음부터 읽었다.
		verify(storage, times(2)).listKeys(isNull(), anyInt());
	}

	@Test
	void 목록을_읽지_못해도_예외를_던지지_않는다() {
		when(storage.listKeys(any(), anyInt())).thenThrow(SdkClientException.create("저장소에 닿지 못했다"));

		assertThat(job.run()).isZero();

		verify(storage, never()).delete(any());
	}

}
