package com.siot.backend.global.common;

import org.springframework.data.domain.PageRequest;

/**
 * 목록 API 의 page·size 를 PageRequest 로 만든다. page 는 0 이상, size 는 1~100 으로 맞춘다.
 * 정렬은 각 쿼리가 정해 두고 클라이언트에게 받지 않는다 (없는 정렬 필드가 500 이 되지 않게, BE #53).
 */
public final class PageRequests {

    public static final int MAX_SIZE = 100;

    private PageRequests() {
    }

    public static PageRequest of(int page, int size) {
        return PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), MAX_SIZE));
    }
}
