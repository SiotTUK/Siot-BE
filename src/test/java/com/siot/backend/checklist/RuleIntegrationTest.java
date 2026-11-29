package com.siot.backend.checklist;

import com.siot.backend.TestcontainersConfiguration;
import com.siot.backend.auth.service.SignupVerificationService;
import com.siot.backend.translation.Translator;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 생활수칙 CRUD (RUL-09~13, ADM-06) API 통합 테스트: 관리자 등록·목록·수정·삭제, 사용자 조회, 입력 검사, 코드 중복.
 */
@SpringBootTest(properties = "siot.translation.async=false") // 저장 응답 직후 번역을 확인한다 (BE #50)
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class RuleIntegrationTest {

    private static final String PASSWORD = "abcd1234";

    @Autowired
    MockMvc mockMvc;
    @Autowired
    JdbcTemplate jdbcTemplate;
    @Autowired
    StringRedisTemplate redisTemplate;

    /** 실제 Gemini 대신 "EN 원문" 형식으로 번역한다 */
    @MockitoBean
    Translator translator;

    private Cookie admin;
    private Cookie user;
    private String code;
    private String category;

    @BeforeEach
    void setUp() throws Exception {
        given(translator.translateAll(anyString())).willAnswer(inv -> Map.of(
                "en", "EN " + inv.getArgument(0), "zh", "ZH " + inv.getArgument(0), "vi", "VI " + inv.getArgument(0)));
        int n = ThreadLocalRandom.current().nextInt(100_000, 999_999);
        code = "RUL-T" + n;
        category = "테스트 분류 " + n;

        String adminEmail = newEmail();
        signup(adminEmail);
        jdbcTemplate.update("UPDATE app_user SET role = 'ADMIN' WHERE email = ?", adminEmail);
        admin = login(adminEmail); // 권한은 로그인할 때 적용된다
        user = signup(newEmail());
    }

    @Test
    void adminCreatesUpdatesListsAndDeletesRule() throws Exception {
        // 등록 (RUL-09): 번역본과 카테고리명 번역을 함께 만든다 (RUL-13)
        create(code, category, "분리배출 방법", "본문입니다", true)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.code").value(code))
                .andExpect(jsonPath("$.data.category").value(category))
                .andExpect(jsonPath("$.data.title").value("분리배출 방법"));

        // 사용자 조회: 목록·상세·FAQ·카테고리, 요청 언어로
        mockMvc.perform(get("/api/rules").param("category", category).cookie(user))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].code").value(code));
        mockMvc.perform(get("/api/rules/{code}", code).param("language", "en").cookie(user))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("EN 분리배출 방법"))
                .andExpect(jsonPath("$.data.content").value("EN 본문입니다"))
                .andExpect(jsonPath("$.data.categoryName").value("EN " + category));
        mockMvc.perform(get("/api/rules/faq").cookie(user))
                .andExpect(jsonPath("$.data[*].ruleCode", hasItem(code)));
        mockMvc.perform(get("/api/rules/categories").param("language", "zh").cookie(user))
                .andExpect(jsonPath("$.data[?(@.category == '" + category + "')].name", hasItem("ZH " + category)));

        // 관리자 목록 (ADM-06)
        mockMvc.perform(get("/api/admin/rules").param("keyword", code).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].title").value("분리배출 방법"))
                .andExpect(jsonPath("$.data[0].faq").value(true))
                .andExpect(jsonPath("$.data[0].deleted").value(false))
                .andExpect(jsonPath("$.data[0].missingLanguages.length()").value(0));

        // 수정 (RUL-10): 원문이 바뀌면 번역을 다시 만든다 (COM-02)
        update(code, null, "바뀐 제목", "바뀐 본문")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("바뀐 제목"))
                .andExpect(jsonPath("$.data.category").value(category)); // 보내지 않으면 그대로
        mockMvc.perform(get("/api/rules/{code}", code).param("language", "vi").cookie(user))
                .andExpect(jsonPath("$.data.title").value("VI 바뀐 제목"));

        // 삭제 (RUL-11): 사용자 화면에서 사라지고, 관리자는 includeDeleted 로 본다
        mockMvc.perform(delete("/api/admin/rules/{code}", code).cookie(admin).with(csrf()))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/rules/{code}", code).cookie(user))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("GUIDE_NOT_FOUND"));
        mockMvc.perform(get("/api/rules/faq").cookie(user))
                .andExpect(jsonPath("$.data[*].ruleCode", not(hasItem(code))));
        mockMvc.perform(get("/api/admin/rules").param("keyword", code).cookie(admin))
                .andExpect(jsonPath("$.data.length()").value(0));
        mockMvc.perform(get("/api/admin/rules").param("keyword", code).param("includeDeleted", "true").cookie(admin))
                .andExpect(jsonPath("$.data[0].deleted").value(true))
                .andExpect(jsonPath("$.data[0].deletedAt").isNotEmpty());
        // 행은 남는다 (이미 보낸 알림·신고가 참조)
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM guide WHERE code = ?", Integer.class, code))
                .isEqualTo(1);

        // 삭제한 항목은 수정·삭제할 수 없다
        update(code, null, "제목", "본문").andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/admin/rules/{code}", code).cookie(admin).with(csrf()))
                .andExpect(status().isNotFound());
    }

    @Test
    void duplicateOrDeletedCodeIsConflictNotServerError() throws Exception {
        create(code, category, "제목", "본문", false).andExpect(status().isCreated());

        // 쓰고 있는 코드 (앞뒤 공백은 지우고 비교)
        create(" " + code + " ", category, "다른 제목", "본문", false)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_GUIDE_CODE"));

        // 삭제한 생활수칙의 코드 (DB unique 위반 500 이 아니라 409)
        mockMvc.perform(delete("/api/admin/rules/{code}", code).cookie(admin).with(csrf()))
                .andExpect(status().isNoContent());
        create(code, category, "다시 등록", "본문", false)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_GUIDE_CODE"));

        // 체크리스트 항목의 코드
        create("CL-01", category, "제목", "본문", false)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_GUIDE_CODE"));
    }

    @Test
    void requiredFieldsAreValidated() throws Exception {
        // 본문 필수 (RUL-09)
        mockMvc.perform(post("/api/admin/rules").cookie(admin).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\",\"category\":\"" + category + "\",\"title\":\"제목\"}"))
                .andExpect(status().isBadRequest());
        create(code, category, "제목", "   ", false).andExpect(status().isBadRequest());
        create(code, " ", "제목", "본문", false).andExpect(status().isBadRequest());
        create(code, category, "", "본문", false).andExpect(status().isBadRequest());
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM guide WHERE code = ?", Integer.class, code))
                .isZero();

        // 수정도 같은 규칙 (RUL-10). 카테고리는 생략할 수 있지만 빈 값은 안 된다
        create(code, category, "제목", "본문", false).andExpect(status().isCreated());
        update(code, null, "제목", "").andExpect(status().isBadRequest());
        update(code, "  ", "제목", "본문").andExpect(status().isBadRequest());
    }

    /** COM-01 생활수칙 오류 신고 → ADM-07 처리. 잘못된 입력은 500 이 아니라 400·404 */
    @Test
    void ruleErrorReportIsValidatedAndProcessed() throws Exception {
        create(code, category, "분리배출 방법", "본문", false).andExpect(status().isCreated());
        long guideId = jdbcTemplate.queryForObject("SELECT guide_id FROM guide WHERE code = ?", Long.class, code);

        String reportJson = """
                {"guideId": %d, "quotedText": "EN wrong sentence", "language": "en", "reason": "TRANSLATION"}
                """.formatted(guideId);
        String body = mockMvc.perform(post("/api/reports").cookie(user).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(reportJson))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.targetType").value("RULE"))
                .andExpect(jsonPath("$.data.targetTitleSnapshot").value("분리배출 방법"))
                .andExpect(jsonPath("$.data.language").value("en"))
                .andExpect(jsonPath("$.data.status").value("RECEIVED"))
                .andReturn().getResponse().getContentAsString();
        int reportId = com.jayway.jsonpath.JsonPath.read(body, "$.data.reportId");

        // 지원하지 않는 언어·사유, 인용 문장 없음 → 400 (이전에는 언어가 DB CHECK 에 걸려 500)
        report("{\"guideId\": " + guideId + ", \"quotedText\": \"x\", \"language\": \"ja\", \"reason\": \"OTHER\"}")
                .andExpect(status().isBadRequest());
        report("{\"guideId\": " + guideId + ", \"quotedText\": \"x\", \"reason\": \"정보 오류\"}")
                .andExpect(status().isBadRequest());
        report("{\"guideId\": " + guideId + ", \"quotedText\": \" \", \"reason\": \"OTHER\"}")
                .andExpect(status().isBadRequest());
        // 대상 없음 → 400, 없는 항목 → 404 (이전에는 외래키 위반 500)
        report("{\"quotedText\": \"x\", \"reason\": \"OTHER\"}").andExpect(status().isBadRequest());
        report("{\"guideId\": 999999999, \"quotedText\": \"x\", \"reason\": \"OTHER\"}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("GUIDE_NOT_FOUND"));

        // ADM-07: 확인 중 → 처리 완료, 모르는 상태는 400
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .patch("/api/admin/reports/{id}", reportId).cookie(admin).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\": \"IN_REVIEW\", \"adminMemo\": \"확인 중\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("IN_REVIEW"));
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .patch("/api/admin/reports/{id}", reportId).cookie(admin).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\": \"DONE\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/admin/reports").param("status", "in_review").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[*].reportId", hasItem(reportId)));
        mockMvc.perform(get("/api/admin/reports").param("status", "DONE").cookie(admin))
                .andExpect(status().isBadRequest());
    }

    /** 잘못된 입력이 DB 제약(CHECK·길이)에 걸려 500 이 되지 않고 400 으로 막히는지 */
    @Test
    void invalidInputsAreRejectedBeforeTheDatabase() throws Exception {
        // 체크리스트 회차 키: 형식이 틀리거나 10자를 넘으면 400 (이전에는 DB CHECK 위반 500)
        for (String periodKey : List.of("2026/11", "2026-13", "abcdefghijk")) {
            mockMvc.perform(put("/api/members/me/checklist/CL-01").cookie(user).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"periodKey\": \"" + periodKey + "\", \"status\": \"DONE\"}"))
                    .andExpect(status().isBadRequest());
        }
        mockMvc.perform(put("/api/members/me/checklist/CL-01").cookie(user).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\": \"DONE\"}"))
                .andExpect(status().isNoContent());

        // 생활수칙: 출처 링크는 http(s) 만, 배지는 100자까지 (이전에는 javascript: 저장, 101자는 500)
        mockMvc.perform(post("/api/admin/rules").cookie(admin).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code":"%s","category":"%s","title":"t","content":"c","sourceUrl":"javascript:alert(1)"}
                                """.formatted(code, category)))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/admin/rules").cookie(admin).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code":"%s","category":"%s","title":"t","content":"c","badge":"%s"}
                                """.formatted(code, category, "가".repeat(101))))
                .andExpect(status().isBadRequest());

        // 알림 설정: 모르는 종류는 400
        mockMvc.perform(put("/api/members/me/notifications/preferences/PROMOTION").cookie(user).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\": false}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(put("/api/members/me/notifications/preferences/tax").cookie(user).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\": false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.kind").value("TAX"));
    }

    private ResultActions report(String json) throws Exception {
        return mockMvc.perform(post("/api/reports").cookie(user).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    /** ADM-06 수정 폼을 채울 원문 전체. 삭제한 항목도 읽는다 */
    @Test
    void adminReadsRuleDetailIncludingDeleted() throws Exception {
        mockMvc.perform(post("/api/admin/rules").cookie(admin).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code":"%s","category":"%s","sortOrder":7,"faq":false,"title":"제목",
                                 "points":["첫 문장","둘째 문장"],"when":"매주 화요일",
                                 "sources":[{"name":"시흥시","url":"https://www.siheung.go.kr"}],
                                 "checkedOn":"2026-11-25"}
                                """.formatted(code, category)))
                .andExpect(status().isCreated());

        mockMvc.perform(get("/api/admin/rules/{code}", code).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.code").value(code))
                .andExpect(jsonPath("$.data.sortOrder").value(7))
                .andExpect(jsonPath("$.data.points[1]").value("둘째 문장"))
                .andExpect(jsonPath("$.data.when").value("매주 화요일"))
                .andExpect(jsonPath("$.data.sources[0].url").value("https://www.siheung.go.kr"))
                .andExpect(jsonPath("$.data.checkedOn").value("2026-11-25"));

        mockMvc.perform(delete("/api/admin/rules/{code}", code).cookie(admin).with(csrf()))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/admin/rules/{code}", code).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("제목"));

        // 생활수칙이 아닌 항목·없는 코드, 일반 회원
        mockMvc.perform(get("/api/admin/rules/{code}", "CL-01").cookie(admin))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("GUIDE_NOT_FOUND"));
        mockMvc.perform(get("/api/admin/rules/{code}", "NO-SUCH").cookie(admin)).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/admin/rules/{code}", code).cookie(user)).andExpect(status().isForbidden());
    }

    /** RUL-04·ADM-06 관리자 FAQ: 등록·목록·수정(언어 통째로 바꿈)·삭제, 회원 화면 반영 */
    @Test
    void adminManagesFaqs() throws Exception {
        create(code, category, "분리배출 방법", "본문", false).andExpect(status().isCreated());

        String created = faq(post("/api/admin/rule-faqs"), """
                {"sortOrder":-100,"ruleCode":"%s","translations":{
                  "ko":{"question":" 분리배출은 언제 해요? ","answer":"매주 화요일"},
                  "en":{"question":"When?","answer":"Tuesdays"}}}
                """.formatted(code))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.ruleCode").value(code))
                .andExpect(jsonPath("$.data.ruleTitle").value("분리배출 방법"))
                .andExpect(jsonPath("$.data.ruleDeleted").value(false))
                .andExpect(jsonPath("$.data.translations.ko.question").value("분리배출은 언제 해요?"))
                .andReturn().getResponse().getContentAsString();
        long faqId = Long.parseLong(created.replaceAll("(?s).*\"faqId\":(\\d+).*", "$1"));

        // 목록 맨 앞, 회원 화면에도 순서대로 (없는 언어는 한국어로)
        mockMvc.perform(get("/api/admin/rule-faqs").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].faqId").value(faqId))
                .andExpect(jsonPath("$.data[0].translations.en.answer").value("Tuesdays"));
        mockMvc.perform(get("/api/rules/faq").param("language", "vi").cookie(user))
                .andExpect(jsonPath("$.data[0].question").value("분리배출은 언제 해요?"))
                .andExpect(jsonPath("$.data[0].ruleCode").value(code));

        // 수정: 보내지 않은 언어(en)는 지우고, 연결을 끊는다
        faq(put("/api/admin/rule-faqs/{faqId}", faqId), """
                {"sortOrder":-100,"ruleCode":"","translations":{
                  "ko":{"question":"바뀐 질문","answer":"바뀐 답"},
                  "zh":{"question":"问题","answer":"回答"}}}
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ruleCode").doesNotExist())
                .andExpect(jsonPath("$.data.translations.en").doesNotExist())
                .andExpect(jsonPath("$.data.translations.zh.question").value("问题"));
        assertThat(jdbcTemplate.queryForList("SELECT language FROM rule_faq_translation WHERE faq_id = ? ORDER BY language",
                String.class, faqId)).containsExactly("ko", "zh");

        // 연결한 생활수칙을 지우면 관리자 목록에 표시된다
        faq(put("/api/admin/rule-faqs/{faqId}", faqId), """
                {"sortOrder":-100,"ruleCode":"%s","translations":{"ko":{"question":"질문","answer":"답"}}}
                """.formatted(code)).andExpect(status().isOk());
        mockMvc.perform(delete("/api/admin/rules/{code}", code).cookie(admin).with(csrf()))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/admin/rule-faqs").cookie(admin))
                .andExpect(jsonPath("$.data[0].ruleDeleted").value(true));

        // 입력 검사: ko 없음·모르는 언어·지운 생활수칙 연결·빈 질문
        faq(post("/api/admin/rule-faqs"), "{\"sortOrder\":1,\"translations\":{\"en\":{\"question\":\"Q\",\"answer\":\"A\"}}}")
                .andExpect(status().isBadRequest());
        faq(post("/api/admin/rule-faqs"), "{\"sortOrder\":1,\"translations\":{\"ko\":{\"question\":\"Q\",\"answer\":\"A\"},"
                + "\"ja\":{\"question\":\"Q\",\"answer\":\"A\"}}}")
                .andExpect(status().isBadRequest());
        faq(post("/api/admin/rule-faqs"), "{\"sortOrder\":1,\"ruleCode\":\"" + code
                + "\",\"translations\":{\"ko\":{\"question\":\"Q\",\"answer\":\"A\"}}}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("GUIDE_NOT_FOUND"));
        faq(post("/api/admin/rule-faqs"), "{\"sortOrder\":1,\"translations\":{\"ko\":{\"question\":\" \",\"answer\":\"A\"}}}")
                .andExpect(status().isBadRequest());

        // 삭제: 질문·답변도 지운다
        mockMvc.perform(delete("/api/admin/rule-faqs/{faqId}", faqId).cookie(admin).with(csrf()))
                .andExpect(status().isNoContent());
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM rule_faq_translation WHERE faq_id = ?",
                Integer.class, faqId)).isZero();
        mockMvc.perform(delete("/api/admin/rule-faqs/{faqId}", faqId).cookie(admin).with(csrf()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RULE_FAQ_NOT_FOUND"));

        // 일반 회원
        mockMvc.perform(get("/api/admin/rule-faqs").cookie(user)).andExpect(status().isForbidden());
    }

    private ResultActions faq(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
                              String json) throws Exception {
        return mockMvc.perform(request.cookie(admin).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    @Test
    void rulesAdminApisAreForAdminsOnly() throws Exception {
        mockMvc.perform(get("/api/admin/rules").cookie(user)).andExpect(status().isForbidden());
        create(code, category, "제목", "본문", false, user).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/admin/rules")).andExpect(status().isUnauthorized());
    }

    // ---------------------------------------------------------------- helpers

    private ResultActions create(String code, String category, String title, String content, boolean faq) throws Exception {
        return create(code, category, title, content, faq, admin);
    }

    private ResultActions create(String code, String category, String title, String content, boolean faq,
                                 Cookie session) throws Exception {
        return mockMvc.perform(post("/api/admin/rules").cookie(session).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"code":"%s","category":"%s","sortOrder":1,"faq":%s,
                         "title":"%s","content":"%s","docs":["봉투"]}
                        """.formatted(code, category, faq, title, content)));
    }

    private ResultActions update(String code, String category, String title, String content) throws Exception {
        String categoryJson = category == null ? "" : "\"category\":\"" + category + "\",";
        return mockMvc.perform(put("/api/admin/rules/{code}", code).cookie(admin).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{" + categoryJson + "\"title\":\"" + title + "\",\"content\":\"" + content
                        + "\",\"noticeChanged\":false}"));
    }

    private Cookie signup(String email) throws Exception {
        redisTemplate.opsForValue().set(SignupVerificationService.VERIFIED_KEY + email, "1");
        return mockMvc.perform(post("/api/auth/signup").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD
                                + "\",\"passwordConfirm\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getCookie("SIOT_SESSION");
    }

    private Cookie login(String email) throws Exception {
        return mockMvc.perform(post("/api/auth/login").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getCookie("SIOT_SESSION");
    }

    private static String newEmail() {
        return "r" + ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_999_999_999L) + "@example.com";
    }
}
