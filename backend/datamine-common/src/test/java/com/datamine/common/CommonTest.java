package com.datamine.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.datamine.common.security.JwtClaims;
import com.datamine.common.web.PageResponse;

import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.util.List;

class CommonTest {

    @Test
    void pageRequestsAreClamped() {
        Pageable p = PageResponse.request(-3, 5000, Sort.unsorted());
        assertThat(p.getPageNumber()).isZero();
        assertThat(p.getPageSize()).isEqualTo(PageResponse.MAX_SIZE);
        assertThat(PageResponse.request(null, null, Sort.unsorted()).getPageSize())
                .isEqualTo(20);
        assertThat(PageResponse.request(2, 0, Sort.unsorted()).getPageSize()).isEqualTo(1);
    }

    @Test
    void pageResponseHasTheApiShape() {
        PageResponse<String> page =
                PageResponse.of(new PageImpl<>(List.of(1, 2), PageRequest.of(1, 2), 7), i -> "#" + i);
        assertThat(page.content()).containsExactly("#1", "#2");
        assertThat(page.page()).isEqualTo(1);
        assertThat(page.totalElements()).isEqualTo(7);
        assertThat(page.totalPages()).isEqualTo(4);
    }

    @Test
    void shortJwtSecretsAreRefused() {
        assertThatThrownBy(() -> JwtClaims.signingKey("too-short"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("at least 32 bytes");
        assertThat(JwtClaims.signingKey("x".repeat(32)).getAlgorithm()).isEqualTo("HmacSHA256");
    }
}
