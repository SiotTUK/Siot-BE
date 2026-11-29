package com.siot.backend.event.collect;

import com.siot.backend.event.domain.Event;
import com.siot.backend.event.domain.EventTranslation;
import com.siot.backend.event.repository.EventRepository;
import com.siot.backend.event.repository.EventTranslationRepository;
import com.siot.backend.rag.ai.AiUnavailableException;
import com.siot.backend.translation.Translator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

/** BE #48: 번역문이 칸보다 길거나 행사 하나가 실패해도 다른 행사의 번역은 계속된다 */
class EventTranslationUpdaterTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 29);

    private final EventRepository eventRepository = mock(EventRepository.class);
    private final EventTranslationRepository translationRepository = mock(EventTranslationRepository.class);
    private final Translator translator = mock(Translator.class);
    private final TransactionTemplate transactionTemplate = mock(TransactionTemplate.class);
    private EventTranslationUpdater updater;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        when(transactionTemplate.execute(any())).thenAnswer(inv ->
                ((TransactionCallback<Object>) inv.getArgument(0)).doInTransaction(null));
        Event event = Event.manual(1L);
        when(eventRepository.findById(anyLong())).thenReturn(Optional.of(event));
        when(translationRepository.findOriginal(anyLong())).thenAnswer(inv -> {
            Long id = inv.getArgument(0);
            return Optional.of(new EventTranslation(id, "ko", "행사" + id, null, "장소" + id, event.getRevision()));
        });
        when(translationRepository.findById(any())).thenReturn(Optional.empty());
        updater = new EventTranslationUpdater(eventRepository, translationRepository, translator, transactionTemplate,
                Duration.ZERO, duration -> { });
    }

    private static Map<String, String> allLanguages(String text) {
        return Map.of("en", text, "zh", text, "vi", text);
    }

    @Test
    void longTranslationsAreCutToColumnLength() {
        when(eventRepository.findIdsNeedingTranslation(TODAY)).thenReturn(List.of(1L));
        when(translator.translateAll(any())).thenReturn(allLanguages("x".repeat(300)));

        assertThat(updater.translatePending(TODAY)).isEqualTo(1);

        ArgumentCaptor<EventTranslation> saved = ArgumentCaptor.forClass(EventTranslation.class);
        verify(translationRepository, times(3)).save(saved.capture());
        assertThat(saved.getAllValues()).allSatisfy(translation -> {
            assertThat(translation.getTitle()).hasSize(255).endsWith("…");
            assertThat(translation.getVenue()).hasSize(255);
        });
    }

    @Test
    void translatesThePriceInfo() {
        Event event = Event.manual(1L);
        event.editPriceInfo("10만 원 (수료증 발급 포함)", true);
        when(eventRepository.findById(anyLong())).thenReturn(Optional.of(event));
        when(translator.translateAll(any())).thenReturn(allLanguages("Event"));
        when(translator.translateAll("10만 원 (수료증 발급 포함)"))
                .thenReturn(allLanguages("KRW 100,000 (certificate included)"));

        assertThat(updater.translate(1L)).isTrue();

        ArgumentCaptor<EventTranslation> saved = ArgumentCaptor.forClass(EventTranslation.class);
        verify(translationRepository, times(3)).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(EventTranslation::getPriceInfo)
                .containsOnly("KRW 100,000 (certificate included)");
    }

    @Test
    void failedPriceTranslationKeepsTheOtherTranslations() {
        Event event = Event.manual(1L);
        event.editPriceInfo("10만 원", true);
        when(eventRepository.findById(anyLong())).thenReturn(Optional.of(event));
        when(translator.translateAll(any())).thenReturn(allLanguages("Event"));
        when(translator.translateAll("10만 원"))
                .thenThrow(new AiUnavailableException("Translation en still contains Korean"));

        assertThat(updater.translate(1L)).isTrue();

        ArgumentCaptor<EventTranslation> saved = ArgumentCaptor.forClass(EventTranslation.class);
        verify(translationRepository, times(3)).save(saved.capture());
        assertThat(saved.getAllValues()).allSatisfy(translation -> {
            assertThat(translation.getTitle()).isEqualTo("Event");
            assertThat(translation.getPriceInfo()).isNull();
        });
    }

    @Test
    void unexpectedFailureOnOneEventDoesNotStopTheOthers() {
        when(eventRepository.findIdsNeedingTranslation(TODAY)).thenReturn(List.of(1L, 2L));
        when(translator.translateAll("행사1")).thenThrow(new IllegalStateException("boom"));
        when(translator.translateAll("행사2")).thenReturn(allLanguages("Event 2"));
        when(translator.translateAll("장소2")).thenReturn(allLanguages("Venue 2"));

        assertThat(updater.translatePending(TODAY)).isEqualTo(1);
        verify(translationRepository, times(3)).save(any(EventTranslation.class));
    }
}
