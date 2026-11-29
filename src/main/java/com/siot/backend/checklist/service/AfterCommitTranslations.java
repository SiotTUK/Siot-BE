package com.siot.backend.checklist.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 관리자 문구 저장 뒤의 자동 번역(RUL-13·COM-02)을 DB 트랜잭션 밖에서 실행한다 (BE #50).
 * <p>
 * Gemini 번역은 칸마다 한 번씩, 호출마다 최대 20초·재시도가 있어 수십 초~몇 분이 걸릴 수 있다. 트랜잭션 안에서 부르면
 * 그동안 DB 연결과 행 잠금을 잡고 있으므로, 한국어 원문을 커밋한 뒤 번역을 시작하고 저장 응답은 기다리지 않는다.
 * 롤백되면 번역하지 않는다.
 * <p>
 * 번역은 전용 스레드 하나에서 저장한 순서대로 한다. 같은 항목을 연달아 고쳐도 나중 원문의 번역이 마지막에 저장되고,
 * 무료 한도(분당 요청 수)를 여러 관리자가 동시에 쓰지 않는다. 밀린 작업이 {@link #QUEUE_CAPACITY} 를 넘으면
 * 그 번역은 건너뛴다 (다음 원문 저장 때 다시 만들고, 화면은 그동안 한국어 원문 + '번역 준비 중').
 * <p>
 * {@code siot.translation.async=false} 면 커밋 직후 같은 스레드에서 실행한다 (통합 테스트가 응답 직후 번역을 확인할 때만).
 * 커밋 직후에는 끝난 트랜잭션의 자원이 아직 묶여 있으므로, 작업이 DB 에 쓸 때는 새 트랜잭션(REQUIRES_NEW)을 연다.
 */
@Slf4j
@Component
public class AfterCommitTranslations implements DisposableBean {

    static final int QUEUE_CAPACITY = 100;

    private final ExecutorService executor;

    public AfterCommitTranslations(@Value("${siot.translation.async:true}") boolean async) {
        this.executor = async ? newSingleThreadExecutor() : null;
    }

    private static ExecutorService newSingleThreadExecutor() {
        AtomicInteger count = new AtomicInteger();
        return new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(QUEUE_CAPACITY),
                runnable -> {
                    Thread thread = new Thread(runnable, "guide-translation-" + count.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                },
                (runnable, pool) -> log.warn("Guide translation queue is full, skipping a translation job"));
    }

    /**
     * 지금 트랜잭션이 커밋되면 번역 작업을 시작한다. 트랜잭션 밖이면 바로 시작한다.
     * 작업의 예외는 로그만 남긴다 (저장 결과에 영향을 주지 않는다).
     *
     * @param description 로그에 남길 작업 이름 (예: "guide 12")
     */
    public void run(String description, Runnable job) {
        Runnable safe = () -> {
            try {
                job.run();
            } catch (RuntimeException e) {
                log.warn("Translation job failed ({}): {}", description, e.getMessage(), e);
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    submit(safe);
                }
            });
        } else {
            submit(safe);
        }
    }

    private void submit(Runnable job) {
        if (executor == null) {
            job.run();
        } else {
            executor.execute(job);
        }
    }

    @Override
    public void destroy() throws InterruptedException {
        if (executor != null) {
            executor.shutdown();
            if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        }
    }
}
