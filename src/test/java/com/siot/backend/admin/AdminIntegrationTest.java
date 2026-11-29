package com.siot.backend.admin;

import com.jayway.jsonpath.JsonPath;
import com.siot.backend.TestcontainersConfiguration;
import com.siot.backend.auth.service.SignupVerificationService;
import com.siot.backend.member.service.AdminBootstrap;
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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ADM-01 관리자 지정·권한 변경, ADM-08 부정 평가·미응답 질문 관리 통합 테스트.
 */
@SpringBootTest(properties = {"siot.admin.emails=Boss@Example.com, second-admin@example.com",
        "siot.translation.async=false"}) // 저장 응답 직후 번역을 확인한다 (BE #50)
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AdminIntegrationTest {

    private static final String ADMIN_EMAIL = "boss@example.com";
    private static final String PASSWORD = "abcd1234";

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    StringRedisTemplate redisTemplate;

    @Autowired
    AdminBootstrap adminBootstrap;

    /** 실제 Gemini 를 부르지 않게 (COM-02 자동 번역). 기본값은 빈 결과 = 번역 실패 */
    @MockitoBean
    Translator translator;

    @BeforeEach
    void ensureAdminExists() throws Exception {
        Integer exists = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM app_user WHERE email = ?", Integer.class, ADMIN_EMAIL);
        if (exists == 0) {
            signup(ADMIN_EMAIL);
        }
        jdbcTemplate.update("UPDATE app_user SET role = 'ADMIN' WHERE email = ?", ADMIN_EMAIL);
    }

    // ================================================================ ADM-01

    @Test
    void configuredEmailBecomesAdminOnSignup() throws Exception {
        Cookie session = signup("second-admin@example.com");
        mockMvc.perform(get("/api/members/me").cookie(session))
                .andExpect(jsonPath("$.data.role").value("ADMIN"));
        mockMvc.perform(get("/api/admin/members").cookie(session)).andExpect(status().isOk());

        // 목록에 없는 이메일은 일반 회원
        Cookie user = signup(newEmail());
        mockMvc.perform(get("/api/members/me").cookie(user))
                .andExpect(jsonPath("$.data.role").value("USER"));
    }

    @Test
    void bootstrapPromotesExistingConfiguredMember() {
        jdbcTemplate.update("UPDATE app_user SET role = 'USER' WHERE email = ?", ADMIN_EMAIL);

        assertThat(adminBootstrap.promoteConfiguredAdmins()).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT role FROM app_user WHERE email = ?", String.class, ADMIN_EMAIL)).isEqualTo("ADMIN");
        // 이미 관리자면 다시 바꾸지 않는다
        assertThat(adminBootstrap.promoteConfiguredAdmins()).isZero();
    }

    /** 검색어의 _ · % 는 와일드카드가 아니라 글자 그대로 찾는다 */
    @Test
    void memberSearchTreatsUnderscoreLiterally() throws Exception {
        long n = ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_999_999_999L);
        signup("u_" + n + "@example.com");
        signup("ux" + n + "@example.com");
        Cookie admin = login(ADMIN_EMAIL);

        mockMvc.perform(get("/api/admin/members").param("email", "u_" + n).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.content[0].email").value("u_" + n + "@example.com"));
    }

    /** 앱 시작 경로(ApplicationRunner#run)에서도 권한 변경이 저장된다 (내부 호출이라 run 에 트랜잭션이 필요) */
    @Test
    void bootstrapRunPersistsPromotion() throws Exception {
        jdbcTemplate.update("UPDATE app_user SET role = 'USER' WHERE email = ?", ADMIN_EMAIL);

        adminBootstrap.run(new org.springframework.boot.DefaultApplicationArguments());

        assertThat(jdbcTemplate.queryForObject(
                "SELECT role FROM app_user WHERE email = ?", String.class, ADMIN_EMAIL)).isEqualTo("ADMIN");
    }

    @Test
    void adminApisAreForAdminsOnly() throws Exception {
        Cookie user = signup(newEmail());
        mockMvc.perform(get("/api/admin/members").cookie(user)).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/admin/chat/reviews").cookie(user)).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/admin/guides").cookie(user)).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/admin/members")).andExpect(status().isUnauthorized());
    }

    /** 관리자가 먼저, 그다음 가입 최신순 (새로 가입한 일반 회원도 관리자 뒤) */
    @Test
    void memberListPutsAdminsFirst() throws Exception {
        Cookie admin = login(ADMIN_EMAIL);
        String email = newEmail();
        signup(email);

        String body = mockMvc.perform(get("/api/admin/members").param("size", "100").cookie(admin))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        List<String> roles = JsonPath.read(body, "$.data.content[*].role");
        int firstUser = roles.indexOf("USER");
        assertThat(roles).contains("ADMIN");
        assertThat(firstUser).isPositive();
        assertThat(roles.subList(firstUser, roles.size())).allMatch("USER"::equals);
        // 일반 회원 중에서는 가입 최신순
        assertThat(JsonPath.<List<String>>read(body, "$.data.content[*].email").get(firstUser)).isEqualTo(email);
    }

    @Test
    void adminChangesRoleAndTargetMustLogInAgain() throws Exception {
        Cookie admin = login(ADMIN_EMAIL);
        String email = newEmail();
        Cookie oldSession = signup(email);
        long memberId = memberId(email);

        changeRole(admin, memberId, "ADMIN")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.email").value(email))
                .andExpect(jsonPath("$.data.role").value("ADMIN"));

        // 기존 세션은 끊기고, 다시 로그인하면 관리자 권한이 적용된다
        mockMvc.perform(get("/api/members/me").cookie(oldSession)).andExpect(status().isUnauthorized());
        Cookie newSession = login(email);
        mockMvc.perform(get("/api/admin/members").cookie(newSession)).andExpect(status().isOk());

        // 다시 일반 회원으로
        changeRole(admin, memberId, "USER").andExpect(jsonPath("$.data.role").value("USER"));
        mockMvc.perform(get("/api/admin/members").cookie(newSession)).andExpect(status().isUnauthorized());
    }

    @Test
    void adminCannotDemoteSelfAndUnknownMemberIs404() throws Exception {
        Cookie admin = login(ADMIN_EMAIL);
        changeRole(admin, memberId(ADMIN_EMAIL), "USER")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ADMIN_SELF_DEMOTION"));
        changeRole(admin, 999_999_999L, "ADMIN")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MEMBER_NOT_FOUND"));
    }

    @Test
    void membersCanBeSearchedByEmailAndRole() throws Exception {
        Cookie admin = login(ADMIN_EMAIL);
        String email = newEmail();
        signup(email);

        mockMvc.perform(get("/api/admin/members").param("email", email.substring(0, 11).toUpperCase()).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.content[0].email").value(email))
                .andExpect(jsonPath("$.data.content[0].role").value("USER"));

        String admins = mockMvc.perform(get("/api/admin/members").param("role", "ADMIN").param("size", "100")
                        .cookie(admin))
                .andReturn().getResponse().getContentAsString();
        List<String> roles = JsonPath.read(admins, "$.data.content[*].role");
        List<String> emails = JsonPath.read(admins, "$.data.content[*].email");
        assertThat(roles).isNotEmpty().allMatch("ADMIN"::equals);
        assertThat(emails).contains(ADMIN_EMAIL).doesNotContain(email);
    }

    // ================================================================ ADM-08

    @Test
    void negativeAndNoEvidenceAnswersAreListedAndCanBeReviewed() throws Exception {
        Cookie admin = login(ADMIN_EMAIL);
        String email = newEmail();
        signup(email);
        long conversationId = jdbcTemplate.queryForObject(
                "INSERT INTO chat_conversation (user_id, language) VALUES (?, 'en') RETURNING conversation_id",
                Long.class, memberId(email));
        long negative = qa(conversationId, "How do I pay car tax?", "Pay it in June.", "ANSWERED", false,
                "This is wrong [전화번호]");
        long noEvidence = qa(conversationId, "Where is the best restaurant?", "I couldn't find this.", "NO_EVIDENCE",
                null, null);
        long good = qa(conversationId, "When is resident tax due?", "In August.", "ANSWERED", true, null);

        // 전체: 부정 평가 + 근거 없음 (도움이 된 답변은 제외)
        List<Integer> all = reviewIds(admin, "ALL", null);
        assertThat(all).contains((int) negative, (int) noEvidence).doesNotContain((int) good);

        mockMvc.perform(get("/api/admin/chat/reviews").param("type", "NEGATIVE").param("size", "100").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[?(@.messageId == %d)].reason".formatted(negative)).value("NEGATIVE"))
                .andExpect(jsonPath("$.data.content[?(@.messageId == %d)].question".formatted(negative))
                        .value("How do I pay car tax?"))
                .andExpect(jsonPath("$.data.content[?(@.messageId == %d)].feedbackComment".formatted(negative))
                        .value("This is wrong [전화번호]"))
                .andExpect(jsonPath("$.data.content[?(@.messageId == %d)].language".formatted(negative)).value("en"));
        assertThat(reviewIds(admin, "NEGATIVE", null)).doesNotContain((int) noEvidence);
        assertThat(reviewIds(admin, "NO_EVIDENCE", null)).contains((int) noEvidence).doesNotContain((int) negative);

        // 처리 완료 기록
        long adminId = memberId(ADMIN_EMAIL);
        mockMvc.perform(patch("/api/admin/chat/reviews/{id}", noEvidence).cookie(admin).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reviewed\":true,\"adminMemo\":\"맛집 안내는 서비스 범위 밖\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviewed").value(true))
                .andExpect(jsonPath("$.data.adminMemo").value("맛집 안내는 서비스 범위 밖"))
                .andExpect(jsonPath("$.data.reviewedBy").value(adminId))
                .andExpect(jsonPath("$.data.reviewedAt").exists());

        // 미처리만 보기에서 빠지고, 처리 완료만 보기에 나온다
        assertThat(reviewIds(admin, "ALL", false)).contains((int) negative).doesNotContain((int) noEvidence);
        assertThat(reviewIds(admin, "ALL", true)).contains((int) noEvidence);

        // 검토 대상이 아닌 답변
        mockMvc.perform(patch("/api/admin/chat/reviews/{id}", good).cookie(admin).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reviewed\":true}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CHAT_REVIEW_NOT_FOUND"));
    }

    /** 답변 번호로 한 건, 질문·답변·의견 문구로 찾는다 (대소문자 무시, % 는 글자 그대로) */
    @Test
    void reviewsCanBeSearchedByMessageIdAndText() throws Exception {
        Cookie admin = login(ADMIN_EMAIL);
        String email = newEmail();
        signup(email);
        long conversationId = jdbcTemplate.queryForObject(
                "INSERT INTO chat_conversation (user_id, language) VALUES (?, 'en') RETURNING conversation_id",
                Long.class, memberId(email));
        String tag = "Zq" + ThreadLocalRandom.current().nextLong(1_000_000L, 9_999_999L);
        long byQuestion = qa(conversationId, "Where do I renew my " + tag + " card?", "Visit the office.",
                "ANSWERED", false, null);
        long byAnswer = qa(conversationId, "What about fees?", "It costs 100% of " + tag.toLowerCase() + " fee.",
                "NO_EVIDENCE", null, null);
        long byComment = qa(conversationId, "Opening hours?", "9 to 6.", "ANSWERED", false, "old " + tag);
        long other = qa(conversationId, "Parking?", "There is none.", "ANSWERED", false, null);

        assertThat(searchReviews(admin, "keyword", tag.toUpperCase()))
                .containsExactlyInAnyOrder((int) byQuestion, (int) byAnswer, (int) byComment);
        assertThat(searchReviews(admin, "keyword", "100%")).contains((int) byAnswer).doesNotContain((int) other);
        assertThat(searchReviews(admin, "messageId", String.valueOf(byComment))).containsExactly((int) byComment);
        // 검토 대상이 아닌 질문 메시지 번호는 나오지 않는다
        assertThat(searchReviews(admin, "messageId", String.valueOf(byComment - 1))).isEmpty();

        mockMvc.perform(get("/api/admin/chat/reviews").param("keyword", "a".repeat(101)).cookie(admin))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
    }

    private List<Integer> searchReviews(Cookie admin, String param, String value) throws Exception {
        String body = mockMvc.perform(get("/api/admin/chat/reviews").param(param, value).param("size", "100")
                        .cookie(admin))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.data.content[*].messageId");
    }

    // ================================================================ CHK-06 항목 목록

    @Test
    void adminListsGuidesToPickForTextEditing() throws Exception {
        Cookie admin = login(ADMIN_EMAIL);
        String deleted = "DEL-" + ThreadLocalRandom.current().nextLong(1_000_000L, 9_999_999L);
        jdbcTemplate.update("INSERT INTO guide (code, kind, item_type, deleted_at) VALUES (?, 'RULE', 'REQUIRED', now())",
                deleted);

        String body = mockMvc.perform(get("/api/admin/guides").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.code == 'CL-01')].title").value("외국인등록"))
                .andExpect(jsonPath("$.data[?(@.code == 'CL-01')].kind").value("CHECKLIST"))
                .andExpect(jsonPath("$.data[?(@.code == 'LC-01-1')].lifeChangeCode").value("LC-01"))
                .andReturn().getResponse().getContentAsString();
        List<String> codes = JsonPath.read(body, "$.data[*].code");
        List<String> kinds = JsonPath.read(body, "$.data[*].kind");
        assertThat(codes).contains("CL-01", "LC-01-1", "waste-food").doesNotContain(deleted);
        // 체크리스트 → 생활 변화 할 일 → 생활수칙
        assertThat(kinds.lastIndexOf("CHECKLIST")).isLessThan(kinds.indexOf("LIFE_CHANGE_TASK"));
        assertThat(kinds.lastIndexOf("LIFE_CHANGE_TASK")).isLessThan(kinds.indexOf("RULE"));

        String rules = mockMvc.perform(get("/api/admin/guides").param("kind", "rule").cookie(admin))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<List<String>>read(rules, "$.data[*].kind")).isNotEmpty().allMatch("RULE"::equals);

        mockMvc.perform(get("/api/admin/guides").param("kind", "EVENT").cookie(admin))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        // 단건 조회 경로는 그대로
        mockMvc.perform(get("/api/admin/guides/{code}", "CL-01").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.code").value("CL-01"));
    }

    // ================================================================ helpers

    private long qa(long conversationId, String question, String answer, String status, Boolean helpful,
                    String comment) {
        jdbcTemplate.update("INSERT INTO chat_message (conversation_id, role, content) VALUES (?, 'USER', ?)",
                conversationId, question);
        return jdbcTemplate.queryForObject("""
                INSERT INTO chat_message (conversation_id, role, content, answer_status, is_helpful, feedback_comment)
                VALUES (?, 'ASSISTANT', ?, ?, ?, ?) RETURNING message_id""",
                Long.class, conversationId, answer, status, helpful, comment);
    }

    private List<Integer> reviewIds(Cookie admin, String type, Boolean reviewed) throws Exception {
        var request = get("/api/admin/chat/reviews").param("type", type).param("size", "100").cookie(admin);
        if (reviewed != null) {
            request = request.param("reviewed", reviewed.toString());
        }
        String body = mockMvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.data.content[*].messageId");
    }

    // ================================================================ NTF-07 안내 내용 변경

    @Test
    void savingGuideTextRecordsNoticeChangedOnlyForRealChanges() throws Exception {
        Cookie admin = login(ADMIN_EMAIL);
        String code = "T-" + ThreadLocalRandom.current().nextInt(100_000, 999_999);
        jdbcTemplate.update("INSERT INTO guide (code, kind) VALUES (?, 'CHECKLIST')", code);
        long guideId = jdbcTemplate.queryForObject("SELECT guide_id FROM guide WHERE code = ?", Long.class, code);
        jdbcTemplate.update("INSERT INTO guide_translation (guide_id, language, title) VALUES (?, 'ko', '처음 제목')",
                guideId);

        mockMvc.perform(get("/api/admin/guides/{code}/translations/ko", code).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("처음 제목"))
                .andExpect(jsonPath("$.data.noticeChangedAt").doesNotExist());

        // 단순 수정: updated_at 만 바뀌고 notice_changed_at 은 그대로 NULL
        saveGuide(admin, code, "ko", "오타 고친 제목", false)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("오타 고친 제목"))
                .andExpect(jsonPath("$.data.docs[0]").value("여권"))
                .andExpect(jsonPath("$.data.updatedAt").isNotEmpty())
                .andExpect(jsonPath("$.data.noticeChangedAt").doesNotExist());
        assertThat(jdbcTemplate.queryForObject("SELECT notice_changed_at IS NULL FROM guide WHERE guide_id = ?",
                Boolean.class, guideId)).isTrue();
        assertThat(jdbcTemplate.queryForObject("SELECT updated_by FROM guide WHERE guide_id = ?",
                Long.class, guideId)).isEqualTo(memberId(ADMIN_EMAIL));

        // 실제 안내 내용 변경: notice_changed_at 기록
        saveGuide(admin, code, "ko", "기한이 바뀐 제목", true)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.noticeChangedAt").isNotEmpty());
        assertThat(jdbcTemplate.queryForObject("SELECT notice_changed_at IS NOT NULL FROM guide WHERE guide_id = ?",
                Boolean.class, guideId)).isTrue();

        // 번역에 실패하면 (mock 기본값: 빈 결과) 한국어를 번역본으로 저장하지 않는다 → 화면은 원문 + '번역 준비 중'
        mockMvc.perform(get("/api/admin/guides/{code}/translations/en", code).cookie(admin))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("GUIDE_TRANSLATION_NOT_FOUND"));

        // COM-02: 한국어 원문을 고치면 en/zh/vi 번역을 다시 만든다
        given(translator.translateAll(anyString())).willAnswer(inv -> Map.of(
                "en", "EN " + inv.getArgument(0), "zh", "ZH " + inv.getArgument(0), "vi", "VI " + inv.getArgument(0)));
        saveGuide(admin, code, "ko", "다시 고친 제목", false).andExpect(status().isOk());
        mockMvc.perform(get("/api/admin/guides/{code}/translations/en", code).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("EN 다시 고친 제목"))
                .andExpect(jsonPath("$.data.docs[0]").value("EN 여권"));

        // 관리자가 한 언어를 직접 고치면 그 언어만 바뀐다
        saveGuide(admin, code, "en", "English title", false).andExpect(status().isOk());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT title FROM guide_translation WHERE guide_id = ? AND language = 'zh'",
                String.class, guideId)).isEqualTo("ZH 다시 고친 제목");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT title FROM guide_translation WHERE guide_id = ? AND language = 'en'",
                String.class, guideId)).isEqualTo("English title");
    }

    /** BE #23: 문구 조회·저장 응답에 생활수칙 칸(points·when·contact)과 번역 확인 여부(reviewed)가 나온다 */
    @Test
    void guideTextResponseIncludesRuleFieldsAndReviewed() throws Exception {
        Cookie admin = login(ADMIN_EMAIL);
        String code = "t-rule-" + ThreadLocalRandom.current().nextInt(100_000, 999_999);
        jdbcTemplate.update("INSERT INTO guide (code, kind, category) VALUES (?, 'RULE', '쓰레기')", code);
        long guideId = jdbcTemplate.queryForObject("SELECT guide_id FROM guide WHERE code = ?", Long.class, code);
        jdbcTemplate.update("INSERT INTO guide_translation (guide_id, language, title, points, timing, contact, reviewed) "
                + "VALUES (?, 'en', 'Food waste', ARRAY['Use the bin', 'Drain water'], 'Every day', 'Call 031', FALSE)", guideId);

        mockMvc.perform(get("/api/admin/guides/{code}/translations/en", code).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.points[0]").value("Use the bin"))
                .andExpect(jsonPath("$.data.points[1]").value("Drain water"))
                .andExpect(jsonPath("$.data.when").value("Every day"))
                .andExpect(jsonPath("$.data.contact").value("Call 031"))
                .andExpect(jsonPath("$.data.reviewed").value(false));

        // 생활수칙 칸을 보내지 않고 저장하면 그대로 남고, ko 외 언어를 관리자가 고쳤으므로 reviewed=true
        saveGuide(admin, code, "en", "Food waste rules", false)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.points[0]").value("Use the bin"))
                .andExpect(jsonPath("$.data.when").value("Every day"))
                .andExpect(jsonPath("$.data.reviewed").value(true));

        // 체크리스트 항목은 빈 목록·null
        String checklist = "T-" + ThreadLocalRandom.current().nextInt(100_000, 999_999);
        jdbcTemplate.update("INSERT INTO guide (code, kind) VALUES (?, 'CHECKLIST')", checklist);
        jdbcTemplate.update("INSERT INTO guide_translation (guide_id, language, title) "
                + "SELECT guide_id, 'ko', '제목' FROM guide WHERE code = ?", checklist);
        mockMvc.perform(get("/api/admin/guides/{code}/translations/ko", checklist).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.points").isEmpty())
                .andExpect(jsonPath("$.data.when").doesNotExist())
                .andExpect(jsonPath("$.data.contact").doesNotExist());
    }

    /** NTF-07: 체크리스트 항목의 출처 링크·문의 전화도 관리자가 고친다 */
    @Test
    void adminUpdatesGuideSourceUrlAndContact() throws Exception {
        Cookie admin = login(ADMIN_EMAIL);
        String code = "T-" + ThreadLocalRandom.current().nextInt(100_000, 999_999);
        jdbcTemplate.update("INSERT INTO guide (code, kind, contact, source_url) VALUES (?, 'CHECKLIST', '1345', 'https://old.example')", code);

        // 보낸 값만 바꾼다
        patchGuide(admin, code, "{\"sourceUrl\":\" https://www.hikorea.go.kr \"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sourceUrl").value("https://www.hikorea.go.kr"))
                .andExpect(jsonPath("$.data.contact").value("1345"))
                .andExpect(jsonPath("$.data.updatedAt").isNotEmpty());
        assertThat(jdbcTemplate.queryForObject("SELECT updated_by FROM guide WHERE code = ?", Long.class, code))
                .isEqualTo(memberId(ADMIN_EMAIL));

        // 빈 문자열은 지운다
        patchGuide(admin, code, "{\"contact\":\"\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.contact").doesNotExist())
                .andExpect(jsonPath("$.data.sourceUrl").value("https://www.hikorea.go.kr"));

        // 링크 형식, 없는 항목, 일반 회원
        patchGuide(admin, code, "{\"sourceUrl\":\"javascript:alert(1)\"}").andExpect(status().isBadRequest());
        patchGuide(admin, "NO-SUCH-CODE", "{\"contact\":\"1\"}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("GUIDE_NOT_FOUND"));
        patchGuide(signup(newEmail()), code, "{\"contact\":\"1\"}").andExpect(status().isForbidden());
    }

    @Test
    void adminReadsGuideSourceUrlAndContact() throws Exception {
        Cookie admin = login(ADMIN_EMAIL);
        String code = "T-" + ThreadLocalRandom.current().nextInt(100_000, 999_999);
        jdbcTemplate.update("INSERT INTO guide (code, kind, contact, source_url) VALUES (?, 'RULE', '1345', 'https://old.example')", code);

        mockMvc.perform(get("/api/admin/guides/{code}", code).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.code").value(code))
                .andExpect(jsonPath("$.data.kind").value("RULE"))
                .andExpect(jsonPath("$.data.sourceUrl").value("https://old.example"))
                .andExpect(jsonPath("$.data.contact").value("1345"));

        // 지운 값은 응답에서 빠지고, 조회는 수정 기록을 남기지 않는다
        patchGuide(admin, code, "{\"sourceUrl\":\"\"}").andExpect(status().isOk());
        String updatedAt = jdbcTemplate.queryForObject("SELECT updated_at::text FROM guide WHERE code = ?", String.class, code);
        mockMvc.perform(get("/api/admin/guides/{code}", code).cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sourceUrl").doesNotExist())
                .andExpect(jsonPath("$.data.contact").value("1345"));
        assertThat(jdbcTemplate.queryForObject("SELECT updated_at::text FROM guide WHERE code = ?", String.class, code))
                .isEqualTo(updatedAt);

        mockMvc.perform(get("/api/admin/guides/{code}", "NO-SUCH-CODE").cookie(admin))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("GUIDE_NOT_FOUND"));
        mockMvc.perform(get("/api/admin/guides/{code}", code).cookie(signup(newEmail())))
                .andExpect(status().isForbidden());
    }

    private ResultActions patchGuide(Cookie session, String code, String json) throws Exception {
        return mockMvc.perform(patch("/api/admin/guides/{code}", code).cookie(session).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    @Test
    void savingGuideTextValidatesInput() throws Exception {
        Cookie admin = login(ADMIN_EMAIL);
        saveGuide(admin, "NO-SUCH-CODE", "ko", "제목", false)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("GUIDE_NOT_FOUND"));
        saveGuide(admin, "CL-01", "ja", "제목", false).andExpect(status().isBadRequest());
        mockMvc.perform(put("/api/admin/guides/CL-01/translations/ko").cookie(admin).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"제목\"}"))   // noticeChanged 없음
                .andExpect(status().isBadRequest());

        Cookie user = signup(newEmail());
        saveGuide(user, "CL-01", "ko", "제목", false).andExpect(status().isForbidden());
    }

    private ResultActions saveGuide(Cookie session, String code, String language, String title,
                                    boolean noticeChanged) throws Exception {
        return mockMvc.perform(put("/api/admin/guides/{code}/translations/{language}", code, language)
                .cookie(session).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"" + title + "\",\"docs\":[\"여권\",\" 사진 \"],\"fee\":\"30,000원\","
                        + "\"noticeChanged\":" + noticeChanged + "}"));
    }

    private ResultActions changeRole(Cookie admin, long memberId, String role) throws Exception {
        return mockMvc.perform(put("/api/admin/members/{id}/role", memberId).cookie(admin).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"role\":\"" + role + "\"}"));
    }

    private long memberId(String email) {
        return jdbcTemplate.queryForObject("SELECT user_id FROM app_user WHERE email = ?", Long.class, email);
    }

    private Cookie signup(String email) throws Exception {
        redisTemplate.opsForValue().set(SignupVerificationService.VERIFIED_KEY + email, "1");
        MvcResult result = mockMvc.perform(post("/api/auth/signup").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD
                                + "\",\"passwordConfirm\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        return result.getResponse().getCookie("SIOT_SESSION");
    }

    private Cookie login(String email) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return result.getResponse().getCookie("SIOT_SESSION");
    }

    private String newEmail() {
        return "a" + ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_999_999_999L) + "@example.com";
    }
}
