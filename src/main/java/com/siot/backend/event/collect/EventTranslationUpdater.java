package com.siot.backend.event.collect;

import com.siot.backend.event.domain.Event;
import com.siot.backend.event.domain.EventTranslation;
import com.siot.backend.event.domain.EventTranslationId;
import com.siot.backend.event.repository.EventRepository;
import com.siot.backend.event.repository.EventTranslationRepository;
import com.siot.backend.rag.ai.AiUnavailableException;
import com.siot.backend.translation.Translator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 행사 번역 (EVE-02, COM-02). 번역 대상은 행사명·상세 설명·장소·요금 안내.
 * <ul>
 *     <li>보이는 행사(ACTIVE, 끝나지 않음) 중 en/zh/vi 번역이 없거나 source_revision 이 event.revision 과 다른 것만</li>
 *     <li>Gemini 호출은 트랜잭션 밖에서, 호출 사이에 쉰다 (무료 등급 분당 한도)</li>
 *     <li>번역이 실패하면(AiUnavailableException) 이번 주기는 멈추고 남은 행사는 다음 주기에 다시 한다.
 *         수집 결과(event_collection_run)는 실패로 보지 않는다</li>
 *     <li>행사 하나의 다른 오류(저장 실패 등)는 로그만 남기고 다음 행사로 넘어간다</li>
 *     <li>관리자가 잠근 번역 칸(*_locked)은 덮어쓰지 않는다</li>
 * </ul>
 */
@Slf4j
public class EventTranslationUpdater {

    /** 테스트에서 쉬는 시간을 건너뛰기 위한 대기 */
    @FunctionalInterface
    public interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    private final EventRepository eventRepository;
    private final EventTranslationRepository translationRepository;
    private final Translator translator;
    private final TransactionTemplate transactionTemplate;
    private final Duration pause;
    private final Sleeper sleeper;

    public EventTranslationUpdater(EventRepository eventRepository, EventTranslationRepository translationRepository,
                                   Translator translator, TransactionTemplate transactionTemplate, Duration pause,
                                   Sleeper sleeper) {
        this.eventRepository = eventRepository;
        this.translationRepository = translationRepository;
        this.translator = translator;
        this.transactionTemplate = transactionTemplate;
        this.pause = pause;
        this.sleeper = sleeper;
    }

    /** 원문과 revision 을 함께 읽은 것 */
    private record Original(int revision, String title, String description, String venue, String priceInfo) {
    }

    /** @return 번역을 저장한 행사 수 */
    public int translatePending(LocalDate today) {
        List<Long> ids = eventRepository.findIdsNeedingTranslation(today);
        int translated = 0;
        boolean first = true;
        for (Long eventId : ids) {
            try {
                if (!first) {
                    sleeper.sleep(pause);
                }
                first = false;
                if (translate(eventId)) {
                    translated++;
                }
            } catch (AiUnavailableException e) {
                log.warn("Event translation stopped at event {} ({} of {} done), will retry next cycle: {}",
                        eventId, translated, ids.size(), e.getMessage());
                break;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (RuntimeException e) {
                // 행사 하나의 예상하지 못한 오류(저장 실패 등)로 뒤의 행사까지 멈추지 않게 넘어간다 (BE #48)
                log.error("Event translation failed for event {}, skipping", eventId, e);
            }
        }
        return translated;
    }

    /**
     * 행사 하나의 en/zh/vi 번역을 지금 원문(ko)으로 만든다 (수집 주기, 관리자 등록 직후).
     * 트랜잭션 안에서 부르지 않는다 (Gemini 호출 동안 연결을 잡지 않게).
     *
     * @return 저장했으면 true. 행사·원문이 없거나 번역하는 동안 원문이 바뀌었으면 false
     * @throws AiUnavailableException 번역 실패 (source_revision 은 그대로라 다음 주기에 다시 한다)
     */
    public boolean translate(Long eventId) {
        Optional<Original> original = transactionTemplate.execute(status -> readOriginal(eventId));
        if (original == null || original.isEmpty()) {
            return false;
        }
        Map<String, String> titles = translateAll(original.get().title());
        Map<String, String> descriptions = translateAll(original.get().description());
        Map<String, String> venues = translateAll(original.get().venue());
        Map<String, String> prices = translatePrice(eventId, original.get().priceInfo());
        Boolean saved = transactionTemplate.execute(status ->
                save(eventId, original.get().revision(), titles, descriptions, venues, prices));
        return Boolean.TRUE.equals(saved);
    }

    private Optional<Original> readOriginal(Long eventId) {
        Optional<Event> event = eventRepository.findById(eventId);
        Optional<EventTranslation> ko = translationRepository.findOriginal(eventId);
        if (event.isEmpty() || ko.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new Original(event.get().getRevision(), ko.get().getTitle(), ko.get().getDescription(),
                ko.get().getVenue(), event.get().getPriceInfo()));
    }

    /**
     * 요금 안내 번역. "10만 원"처럼 짧은 글은 번역에 한글이 남아 실패하기 쉬운데, 그 때문에 이 행사와 뒤의 행사 번역까지
     * 멈추지 않게 실패하면 언어마다 null 로 둔다 (회원 화면은 한국어 원문을 보여 준다)
     */
    private Map<String, String> translatePrice(Long eventId, String priceInfo) {
        try {
            return translateAll(priceInfo);
        } catch (AiUnavailableException e) {
            log.warn("Event {} price translation failed, showing the Korean text: {}", eventId, e.getMessage());
            return translateAll(null);
        }
    }

    /** 원문이 비어 있으면 호출하지 않고 언어마다 null */
    private Map<String, String> translateAll(String text) {
        if (text == null || text.isBlank()) {
            Map<String, String> empty = new HashMap<>();
            Translator.TARGET_LANGUAGES.forEach(language -> empty.put(language, null));
            return empty;
        }
        return translator.translateAll(text);
    }

    /** 번역하는 동안 원문이 다시 바뀌었으면 저장하지 않는다 (다음 주기에 새 원문으로) */
    private boolean save(Long eventId, int revision, Map<String, String> titles, Map<String, String> descriptions,
                         Map<String, String> venues, Map<String, String> prices) {
        Optional<Event> event = eventRepository.findById(eventId);
        if (event.isEmpty() || event.get().getRevision() != revision) {
            return false;
        }
        for (String language : Translator.TARGET_LANGUAGES) {
            // 번역문은 고유명사 뒤에 원문을 붙여 원문보다 길어지기 쉽다. VARCHAR(255) 칸에 맞춘다 (BE #48)
            String title = EventTexts.limit(titles.get(language));
            String venue = EventTexts.limit(venues.get(language));
            Optional<EventTranslation> row = translationRepository.findById(new EventTranslationId(language, eventId));
            if (row.isPresent()) {
                row.get().applyTranslation(title, descriptions.get(language), venue, prices.get(language), revision);
            } else if (title != null && !title.isBlank()) {
                translationRepository.save(new EventTranslation(eventId, language, title,
                        descriptions.get(language), venue, prices.get(language), revision));
            }
        }
        return true;
    }
}
