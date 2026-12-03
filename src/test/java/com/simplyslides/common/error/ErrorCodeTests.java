package com.simplyslides.common.error;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

class ErrorCodeTests {

	// docs/api.md "에러 코드" 표의 행: | 400 | `VALIDATION_FAILED` | 언제 |
	private static final Pattern TABLE_ROW = Pattern.compile("^\\| (\\d{3}) \\| `([A-Z_]+)` \\|.*$", Pattern.MULTILINE);

	@Test
	void ErrorCode는_api_문서의_에러_코드_표와_일치한다() throws IOException {
		String apiDoc = Files.readString(Path.of("docs/api.md"));
		List<String> documented = TABLE_ROW.matcher(apiDoc).results().map(row -> row.group(1) + " " + row.group(2)).toList();

		List<String> implemented = Arrays.stream(ErrorCode.values())
			.map(code -> code.status().value() + " " + code.name())
			.toList();

		assertThat(documented).isNotEmpty();
		assertThat(implemented).containsExactlyInAnyOrderElementsOf(documented);
	}

}
