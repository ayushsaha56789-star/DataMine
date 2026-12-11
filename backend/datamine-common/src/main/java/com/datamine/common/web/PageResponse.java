package com.datamine.common.web;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.util.List;
import java.util.function.Function;

/** The paged-list shape of the API: {@code {content, page, size, totalElements, totalPages}}. */
public record PageResponse<T>(List<T> content, int page, int size, long totalElements, int totalPages) {

    /** Largest page a client may ask for. */
    public static final int MAX_SIZE = 200;

    public static <E, T> PageResponse<T> of(Page<E> page, Function<E, T> mapper) {
        return new PageResponse<>(
                page.getContent().stream().map(mapper).toList(),
                page.getNumber(),
                page.getSize(),
                page.getTotalElements(),
                page.getTotalPages());
    }

    /** A page request with the page clamped to {@code >= 0} and the size to {@code 1..MAX_SIZE}. */
    public static Pageable request(Integer page, Integer size, Sort sort) {
        int p = page == null ? 0 : Math.max(page, 0);
        int s = size == null ? 20 : Math.clamp(size, 1, MAX_SIZE);
        return PageRequest.of(p, s, sort);
    }
}
