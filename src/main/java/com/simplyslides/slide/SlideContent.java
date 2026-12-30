package com.simplyslides.slide;

import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 슬라이드 내용. 레이아웃마다 칸 구성이 달라서 레이아웃 하나에 record 하나를 둔다(docs/spec.md 레이아웃 표와 같은 순서).
 * 여기는 "어떤 칸이 있나"만 적는다. "어떤 칸이 필수인가"는 LayoutRules에 있다.
 * sealed: 여기 적힌 record만 이 인터페이스를 구현할 수 있다. 레이아웃이 늘면 컴파일러가 규칙이 빠진 곳을 알려 준다.
 * 비어 있는 선택 칸(null)은 JSON에 쓰지 않는다. 요청에 모르는 칸이 있으면 버린다(레이아웃을 바꾸면 남는 칸이 사라진다).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public sealed interface SlideContent {

	/** 이 내용에 들어 있는 이미지 칸 전부. 이미지가 이 덱의 것인지 확인할 때 쓴다. */
	@JsonIgnore
	default List<ImageSlot> imageSlots() {
		return List.of();
	}

	// ── 구조 ──

	/** 앞표지: 제목, 부제·발표자·날짜 한 줄, 배경 사진 */
	record FrontCover(String title, String subtitle, ImageSlot image) implements SlideContent {
		@Override
		public List<ImageSlot> imageSlots() {
			return slots(image);
		}
	}

	/** 뒷표지: 마무리 문장, 연락처 한 줄, 배경 사진 */
	record BackCover(String message, String contact, ImageSlot image) implements SlideContent {
		@Override
		public List<ImageSlot> imageSlots() {
			return slots(image);
		}
	}

	/** 구성원: 사람 여러 명 */
	record Team(List<Member> members) implements SlideContent {

		/** 한 사람: 이름, 역할 한 줄, 사진 */
		@JsonInclude(JsonInclude.Include.NON_NULL)
		public record Member(String name, String role, ImageSlot image) {
		}

		@Override
		public List<ImageSlot> imageSlots() {
			return members == null ? List.of()
					: members.stream().filter(Objects::nonNull).map(Member::image).filter(Objects::nonNull).toList();
		}
	}

	/** 목차: 항목 여러 개 */
	record Agenda(List<String> items) implements SlideContent {
	}

	// ── 강조 ──

	/**
	 * 강조할 글자 범위. 한 장에 하나라서 목록이 아니라 값 하나다. 없으면(null) 글 전체가 강조다.
	 * start 이상 end 미만이고 단위는 UTF-16이다(String.length()와 JS의 length가 같은 단위다).
	 */
	record Emphasis(String field, Integer start, Integer end) {
	}

	/** 한 문장: 문장, 강조할 범위 */
	record Statement(String text, Emphasis emphasis) implements SlideContent {
	}

	/** 사진 꽉: 사진, 캡션 */
	record FullPhoto(ImageSlot image, String caption) implements SlideContent {
		@Override
		public List<ImageSlot> imageSlots() {
			return slots(image);
		}
	}

	/** 사진+글: 사진, 글, 강조할 범위 */
	record PhotoText(ImageSlot image, String text, Emphasis emphasis) implements SlideContent {
		@Override
		public List<ImageSlot> imageSlots() {
			return slots(image);
		}
	}

	/** 큰 숫자: 숫자, 설명 */
	record BigNumber(String number, String description) implements SlideContent {
	}

	private static List<ImageSlot> slots(ImageSlot image) {
		return Stream.ofNullable(image).toList();
	}

}
