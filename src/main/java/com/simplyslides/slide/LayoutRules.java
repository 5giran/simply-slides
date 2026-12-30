package com.simplyslides.slide;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;
import com.simplyslides.common.error.Violation;
import com.simplyslides.slide.ImageSlot.Crop;
import com.simplyslides.slide.SlideContent.Agenda;
import com.simplyslides.slide.SlideContent.BackCover;
import com.simplyslides.slide.SlideContent.BigNumber;
import com.simplyslides.slide.SlideContent.Emphasis;
import com.simplyslides.slide.SlideContent.FrontCover;
import com.simplyslides.slide.SlideContent.FullPhoto;
import com.simplyslides.slide.SlideContent.PhotoText;
import com.simplyslides.slide.SlideContent.Statement;
import com.simplyslides.slide.SlideContent.Team;

/**
 * 레이아웃 규칙. "한 페이지에 강조 하나"를 서버가 강제하는 곳이다.
 * 검증은 "필수 칸이 찼나"와, 만든 사람이 강조할 글자를 고른 경우 "그 범위가 글 안에 있나"다. 글자 수는 규칙으로 막지 않는다.
 * DB 없이 내용만 보고 판단한다. 이미지가 이 덱의 것인지는 SlideService가 따로 확인한다.
 */
public final class LayoutRules {

	public static final int MAX_TEAM_MEMBERS = 6;

	public static final int MAX_AGENDA_ITEMS = 7;

	private static final String REQUIRED = "REQUIRED";

	private static final String TOO_MANY = "TOO_MANY";

	private static final String UNKNOWN = "UNKNOWN";

	private static final String OUT_OF_RANGE = "OUT_OF_RANGE";

	// 어긴 칸을 모아 한 번에 알려 준다.
	private final List<Violation> violations = new ArrayList<>();

	private LayoutRules() {
	}

	/** 규칙을 어기면 400(LAYOUT_RULE_VIOLATION, TEAM_MEMBER_LIMIT, INVALID_CROP)을 던진다. */
	public static void check(SlideContent content) {
		LayoutRules rules = new LayoutRules();
		// docs/spec.md 레이아웃 표와 같은 순서. 필수 칸만 적는다(적지 않은 글자 칸은 선택).
		switch (content) {
			case FrontCover c -> {
				rules.required("title", c.title());
				rules.optionalImage("image", c.image());
			}
			case BackCover c -> {
				rules.required("message", c.message());
				rules.optionalImage("image", c.image());
			}
			case Team c -> rules.members(c.members());
			case Agenda c -> rules.items(c.items());
			case Statement c -> {
				rules.required("text", c.text());
				rules.emphasis(c.emphasis(), Map.of("text", Objects.requireNonNullElse(c.text(), "")));
			}
			case FullPhoto c -> rules.requiredImage("image", c.image());
			case PhotoText c -> {
				rules.requiredImage("image", c.image());
				rules.required("text", c.text());
				rules.emphasis(c.emphasis(), Map.of("text", Objects.requireNonNullElse(c.text(), "")));
			}
			case BigNumber c -> rules.required("number", c.number());
		}
		if (!rules.violations.isEmpty()) {
			throw new ApiException(ErrorCode.LAYOUT_RULE_VIOLATION, "레이아웃의 필수 칸이 비어 있거나, 개수나 강조 범위가 맞지 않습니다.",
					rules.violations);
		}
	}

	private void required(String field, String text) {
		if (text == null || text.isBlank()) {
			violations.add(new Violation(field, REQUIRED));
		}
	}

	private void requiredImage(String field, ImageSlot image) {
		if (image == null) {
			violations.add(new Violation(field, REQUIRED));
			return;
		}
		optionalImage(field, image);
	}

	private void optionalImage(String field, ImageSlot image) {
		if (image == null) {
			return;
		}
		if (image.imageId() == null) {
			violations.add(new Violation(field + ".imageId", REQUIRED));
		}
		if (image.crop() != null && !isInsideImage(image.crop())) {
			throw new ApiException(ErrorCode.INVALID_CROP, "이미지에서 보일 영역은 0~1 범위 안이어야 합니다.");
		}
	}

	// 구성원: 1~6명, 한 사람마다 이름 필수.
	private void members(List<Team.Member> members) {
		if (members == null || members.isEmpty()) {
			violations.add(new Violation("members", REQUIRED));
			return;
		}
		if (members.size() > MAX_TEAM_MEMBERS) {
			throw new ApiException(ErrorCode.TEAM_MEMBER_LIMIT,
					"구성원은 한 장에 %d명까지입니다. 다음 장에 이어서 만드세요.".formatted(MAX_TEAM_MEMBERS));
		}
		for (int i = 0; i < members.size(); i++) {
			Team.Member member = members.get(i);
			String field = "members[" + i + "]";
			if (member == null) {
				violations.add(new Violation(field, REQUIRED));
				continue;
			}
			required(field + ".name", member.name());
			optionalImage(field + ".image", member.image());
		}
	}

	// 목차: 1~7개, 빈 항목 없음.
	private void items(List<String> items) {
		if (items == null || items.isEmpty()) {
			violations.add(new Violation("items", REQUIRED));
			return;
		}
		if (items.size() > MAX_AGENDA_ITEMS) {
			violations.add(new Violation("items", TOO_MANY));
			return;
		}
		for (int i = 0; i < items.size(); i++) {
			required("items[" + i + "]", items.get(i));
		}
	}

	// 강조할 글자 범위. texts는 강조를 고를 수 있는 글 칸(칸 이름 → 글)이다.
	private void emphasis(Emphasis emphasis, Map<String, String> texts) {
		if (emphasis == null) {
			return;
		}
		if (emphasis.field() == null || !texts.containsKey(emphasis.field())) {
			violations.add(new Violation("emphasis.field", UNKNOWN));
			return;
		}
		String text = texts.get(emphasis.field());
		// 글이 비었으면 required가 이미 알렸다. 범위까지 틀렸다고 하지 않는다.
		if (!text.isBlank() && !isInsideText(emphasis, text)) {
			violations.add(new Violation("emphasis", OUT_OF_RANGE));
		}
	}

	// 범위가 글 안에 있고, 빈칸뿐이 아니고, 그림 글자처럼 UTF-16 두 칸을 쓰는 글자의 가운데를 자르지 않는다.
	private static boolean isInsideText(Emphasis emphasis, String text) {
		if (emphasis.start() == null || emphasis.end() == null) {
			return false;
		}
		int start = emphasis.start();
		int end = emphasis.end();
		return start >= 0 && start < end && end <= text.length() && !splitsLetter(text, start) && !splitsLetter(text, end)
				&& !text.substring(start, end).isBlank();
	}

	private static boolean splitsLetter(String text, int index) {
		return index > 0 && index < text.length() && Character.isSurrogatePair(text.charAt(index - 1), text.charAt(index));
	}

	// 영역이 원본 이미지 안에 있는가: 네 값이 모두 있고 0~1이며, 넓이가 있고, 오른쪽·아래 끝이 1을 넘지 않는다.
	private static boolean isInsideImage(Crop crop) {
		if (crop.x() == null || crop.y() == null || crop.width() == null || crop.height() == null) {
			return false;
		}
		// 0.1 + 0.9처럼 소수 계산에서 생기는 아주 작은 오차는 봐준다.
		double tolerance = 1e-9;
		return crop.x() >= 0 && crop.y() >= 0 && crop.width() > 0 && crop.height() > 0
				&& crop.x() + crop.width() <= 1 + tolerance && crop.y() + crop.height() <= 1 + tolerance;
	}

}
