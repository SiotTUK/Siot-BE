package com.siot.backend.checklist.service;

import com.siot.backend.checklist.domain.GuideTranslation;
import com.siot.backend.checklist.repository.GuideTranslationRepository;
import com.siot.backend.translation.Translator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 항목(체크리스트·생활 변화 할 일·생활수칙) 한국어 원문으로 en/zh/vi 번역을 다시 만든다 (COM-02, RUL-13).
 * 원문이 바뀌면 호출한다. 제목 번역에 실패한 언어는 저장하지 않고 (화면은 한국어 원문 + '번역 준비 중'),
 * 제목 외 칸의 번역에 실패하면 그 칸만 비워 둔다.
 * <p>
 * 관리자 저장은 {@link #regenerateLatest}를 커밋 뒤에 부른다 ({@link AfterCommitTranslations}, BE #50):
 * 원문 읽기·번역 저장은 각각 짧은 트랜잭션이고, Gemini 호출은 그 사이 트랜잭션 밖에서 한다.
 */
@Slf4j
@Component
public class GuideTranslationGenerator {

    private final GuideTranslationRepository guideTranslationRepository;
    private final Translator translator;
    /** 읽기·쓰기마다 여는 새 트랜잭션 (커밋 직후 호출돼도 끝난 트랜잭션에 섞이지 않게) */
    private final TransactionOperations newTransaction;

    @Autowired
    public GuideTranslationGenerator(GuideTranslationRepository guideTranslationRepository, Translator translator,
                                     PlatformTransactionManager transactionManager) {
        this(guideTranslationRepository, translator, requiresNew(transactionManager));
    }

    GuideTranslationGenerator(GuideTranslationRepository guideTranslationRepository, Translator translator,
                              TransactionOperations newTransaction) {
        this.guideTranslationRepository = guideTranslationRepository;
        this.translator = translator;
        this.newTransaction = newTransaction;
    }

    private static TransactionOperations requiresNew(PlatformTransactionManager transactionManager) {
        if (transactionManager == null) {
            return TransactionOperations.withoutTransaction();
        }
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template;
    }

    /**
     * 그 항목의 지금 한국어 원문으로 번역을 다시 만든다. 트랜잭션 밖(커밋 뒤)에서 부른다.
     * 번역하는 동안 원문이 또 바뀌었으면 저장하지 않는다 (나중 저장이 건 번역이 새 원문으로 만든다).
     */
    public void regenerateLatest(Long guideId) {
        GuideTranslation ko = newTransaction.execute(status ->
                guideTranslationRepository.findByGuideIdAndLanguage(guideId, "ko").orElse(null));
        if (ko == null) {
            return;
        }
        List<Object> source = sourceOf(ko);
        Translations translations = translate(ko); // Gemini: 트랜잭션 밖
        newTransaction.executeWithoutResult(status -> {
            GuideTranslation current = guideTranslationRepository.findByGuideIdAndLanguage(guideId, "ko").orElse(null);
            if (current == null || !source.equals(sourceOf(current))) {
                log.info("Skip translation of guide {}: Korean text changed while translating", guideId);
                return;
            }
            write(current, translations);
        });
    }

    /** 번역해서 바로 저장한다 (부르는 쪽의 트랜잭션 안에서) */
    public void regenerate(GuideTranslation ko) {
        try {
            write(ko, translate(ko));
        } catch (Exception e) {
            log.warn("Auto translation failed for guide {}: {}", ko.getGuideId(), e.getMessage());
        }
    }

    /** 칸별 번역 결과 (언어 코드 → 번역문). 실패한 칸은 빈 맵 */
    private record Translations(Map<String, String> titles, Map<String, String> summaries,
                                Map<String, String> contents, Map<String, String> badges,
                                Map<String, String> places, Map<String, String> fees, Map<String, String> laws,
                                Map<String, String> penalties, Map<String, String> sourceNames,
                                List<Map<String, String>> docs, List<Map<String, String>> points,
                                Map<String, String> timings, Map<String, String> contacts) {
    }

    /**
     * 칸마다 한 번씩 en/zh/vi 를 한꺼번에 번역한다. 칸을 한 호출로 묶지 않는 것은, 칸마다 결과를 검사하고(한글이 남았는지 등)
     * 실패한 칸만 비워 두기 위해서다 (한 칸이 실패해도 제목·본문 번역은 쓴다). 빈 칸은 부르지 않는다.
     */
    private Translations translate(GuideTranslation ko) {
        return new Translations(
                translateSafely(ko.getTitle()),
                translateSafely(ko.getSummary()),
                translateSafely(ko.getContent()),
                translateSafely(ko.getBadge()),
                translateSafely(ko.getPlace()),
                translateSafely(ko.getFee()),
                translateSafely(ko.getLaw()),
                translateSafely(ko.getPenalty()),
                translateSafely(ko.getSourceName()),
                ko.getDocs() == null ? List.of() : ko.getDocs().stream().map(this::translateSafely).toList(),
                // #14 생활수칙 칸: 문장 목록·시기·언어별 문의처
                ko.getPoints() == null ? List.of() : ko.getPoints().stream().map(this::translateSafely).toList(),
                translateSafely(ko.getTiming()),
                translateSafely(ko.getContact()));
    }

    private void write(GuideTranslation ko, Translations t) {
        Long guideId = ko.getGuideId();
        for (String lang : Translator.TARGET_LANGUAGES) {
            if (!t.titles().containsKey(lang)) {
                // 제목 번역이 없으면 그 언어는 건드리지 않는다. 원문을 번역인 것처럼 저장하면
                // 화면이 '번역 준비 중'(COM-02) 대신 한국어를 번역본으로 보여 준다. 다음 원문 저장 때 다시 시도한다
                log.warn("Skip {} translation of guide {}: title translation failed", lang, guideId);
                continue;
            }
            GuideTranslation tr = guideTranslationRepository.findByGuideIdAndLanguage(guideId, lang)
                    .orElseGet(() -> GuideTranslation.create(guideId, lang));
            if (tr.isReviewed()) {
                // #14 사람이 확인한 번역은 자동 번역으로 덮어쓰지 않는다 (관리자 문구 저장으로만 고친다)
                log.info("Keep reviewed {} translation of guide {}", lang, guideId);
                continue;
            }
            List<String> translatedPoints = new ArrayList<>();
            for (int i = 0; i < t.points().size(); i++) {
                translatedPoints.add(t.points().get(i).getOrDefault(lang, ko.getPoints().get(i)));
            }
            List<String> translatedDocs = new ArrayList<>();
            for (int i = 0; i < t.docs().size(); i++) {
                translatedDocs.add(t.docs().get(i).getOrDefault(lang, ko.getDocs().get(i)));
            }
            // 번역문은 원문보다 길 수 있다 (예: 베트남어). DB 칸 길이를 넘으면 커밋 때 요청 전체가 실패하므로 자른다
            tr.update(
                    truncate(t.titles().get(lang), VARCHAR_DEFAULT),
                    t.summaries().get(lang),
                    t.contents().get(lang),
                    truncate(t.badges().get(lang), BADGE_LENGTH),
                    t.places().get(lang),
                    translatedDocs,
                    truncate(t.fees().get(lang), VARCHAR_DEFAULT),
                    truncate(t.laws().get(lang), VARCHAR_DEFAULT),
                    t.penalties().get(lang),
                    truncate(t.sourceNames().get(lang), VARCHAR_DEFAULT)
            );
            tr.updateRuleFields(translatedPoints, t.timings().get(lang), t.contacts().get(lang));
            guideTranslationRepository.save(tr);
        }
    }

    /** 번역에 쓰는 원문 칸 전부 (번역하는 동안 원문이 바뀌었는지 비교) */
    private static List<Object> sourceOf(GuideTranslation ko) {
        return Arrays.asList(ko.getTitle(), ko.getSummary(), ko.getContent(), ko.getBadge(), ko.getPlace(),
                ko.getFee(), ko.getLaw(), ko.getPenalty(), ko.getSourceName(), copy(ko.getDocs()),
                copy(ko.getPoints()), ko.getTiming(), ko.getContact());
    }

    private static List<String> copy(List<String> values) {
        return values == null ? null : new ArrayList<>(values);
    }

    /** guide_translation 의 VARCHAR 칸 길이 (title·fee·law·source_name 은 기본 255, badge 는 100) */
    static final int VARCHAR_DEFAULT = 255;
    static final int BADGE_LENGTH = 100;

    static String truncate(String value, int max) {
        if (value == null || value.length() <= max) {
            return value;
        }
        return value.substring(0, max - 1) + "…";
    }

    private Map<String, String> translateSafely(String text) {
        if (text == null || text.isBlank()) {
            return Collections.emptyMap();
        }
        try {
            return translator.translateAll(text);
        } catch (Exception e) {
            log.warn("Translation failed: {}", e.getMessage());
            return Collections.emptyMap();
        }
    }
}
