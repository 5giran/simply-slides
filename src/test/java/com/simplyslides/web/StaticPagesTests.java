package com.simplyslides.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;

import com.simplyslides.TestcontainersConfiguration;

/**
 * 화면은 정적 파일로 나간다(서버 템플릿 없음). 화면 경로(docs/api.md)가 파일로 이어지는지,
 * 파일이 외부 스크립트·인라인 스크립트 없이 우리 서버의 것만 쓰는지 확인한다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class StaticPagesTests {

	@Autowired
	MockMvc mockMvc;

	@Test
	void 홈은_index_html로_이어진다() throws Exception {
		mockMvc.perform(get("/")).andExpect(status().isOk()).andExpect(forwardedUrl("index.html"));
	}

	@Test
	void 편집_화면_경로는_토큰_없이_edit_html로_이어진다() throws Exception {
		mockMvc.perform(get("/e")).andExpect(status().isOk()).andExpect(forwardedUrl("/edit.html"));
	}

	@Test
	void 공유_보기_경로는_share_html로_이어진다() throws Exception {
		mockMvc.perform(get("/p/any-share-token")).andExpect(status().isOk()).andExpect(forwardedUrl("/share.html"));
	}

	@Test
	void PDF_인쇄용_화면_경로는_print_html로_이어진다() throws Exception {
		mockMvc.perform(get("/print")).andExpect(status().isOk()).andExpect(forwardedUrl("/print.html"));
	}

	@ParameterizedTest
	@ValueSource(strings = { "/index.html", "/edit.html", "/share.html", "/print.html" })
	void 화면_파일은_편집_토큰_없이_열린다(String path) throws Exception {
		mockMvc.perform(get(path))
			.andExpect(status().isOk())
			.andExpect(content().contentTypeCompatibleWith("text/html"));
	}

	@ParameterizedTest
	@ValueSource(strings = { "/index.html", "/edit.html", "/share.html", "/print.html" })
	void 화면_파일에는_인라인_스크립트와_인라인_스타일과_외부_주소가_없다(String path) throws Exception {
		String html = mockMvc.perform(get(path)).andReturn().getResponse().getContentAsString();

		// 스크립트는 모두 src가 있는 모듈이다(본문에 코드를 쓰지 않는다). 외부 스크립트를 막는 CSP에서 그대로 동작한다.
		assertThat(html).containsPattern("<script type=\"module\" src=\"/js/[a-z-]+\\.js\"></script>");
		assertThat(html).doesNotContainPattern("<script(?![^>]*\\ssrc=)");
		assertThat(html).doesNotContainPattern("\\son[a-z]+\\s*=");
		assertThat(html).doesNotContain("<style").doesNotContainPattern("\\sstyle\\s*=");
		// 글꼴, CSS, JS, 아이콘 모두 우리 서버에서 받는다.
		assertThat(html).doesNotContain("http://").doesNotContain("https://").doesNotContain("src=\"//");
	}

	@ParameterizedTest
	@ValueSource(strings = { "/js/slide-render.js", "/js/dom.js" })
	void JS_모듈은_자바스크립트_형식으로_나간다(String path) throws Exception {
		// 브라우저는 형식이 자바스크립트가 아닌 ES 모듈을 실행하지 않는다.
		mockMvc.perform(get(path))
			.andExpect(status().isOk())
			.andExpect(content().contentTypeCompatibleWith("text/javascript"));
	}

	@Test
	void 글꼴_파일은_우리_서버가_준다() throws Exception {
		mockMvc.perform(get("/fonts/PretendardVariable.woff2"))
			.andExpect(status().isOk())
			.andExpect(content().contentTypeCompatibleWith("font/woff2"));
	}

	@ParameterizedTest
	@ValueSource(strings = { "/edit.html", "/js/slide-render.js", "/css/slide.css", "/fonts/PretendardVariable.woff2" })
	void 정적_파일은_저장하되_쓸_때마다_확인하게_한다(String path) throws Exception {
		String lastModified = mockMvc.perform(get(path))
			.andExpect(status().isOk())
			.andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-cache"))
			.andReturn()
			.getResponse()
			.getHeader(HttpHeaders.LAST_MODIFIED);

		// 바뀌지 않았으면 본문 없이 304다.
		mockMvc.perform(get(path).header(HttpHeaders.IF_MODIFIED_SINCE, lastModified))
			.andExpect(status().isNotModified());
	}

}
