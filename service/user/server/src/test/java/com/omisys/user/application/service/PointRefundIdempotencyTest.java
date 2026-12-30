package com.omisys.user.application.service;

import com.omisys.user.domain.model.PointHistory;
import com.omisys.user.domain.model.User;
import com.omisys.user.domain.model.vo.PointHistoryType;
import com.omisys.user.domain.repository.PointHistoryRepository;
import com.omisys.user.domain.repository.UserRepository;
import com.omisys.user_dto.infrastructure.PointHistoryDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PointRefundIdempotencyTest {

    private final UserRepository userRepository = mock(UserRepository.class);
    private final PointHistoryRepository historyRepository = mock(PointHistoryRepository.class);
    private final PointHistoryInternalService service =
            new PointHistoryInternalService(historyRepository, userRepository);
    private final User user = new User();
    private final List<PointHistory> histories = new ArrayList<>();

    @BeforeEach
    void setUp() {
        user.updatePoint(BigDecimal.valueOf(1000));
        when(userRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(user));
        when(historyRepository.save(any())).thenAnswer(inv -> {
            PointHistory saved = inv.getArgument(0);
            histories.add(saved);
            ReflectionTestUtils.setField(saved, "id", (long) histories.size());
            return saved;
        });
        when(historyRepository.findFirstByUserIdAndOrderIdAndType(any(), any(), any())).thenAnswer(inv ->
                histories.stream()
                        .filter(h -> h.getOrderId().equals(inv.getArgument(1)) && h.getType() == inv.getArgument(2))
                        .findFirst());
    }

    @Test
    @DisplayName("같은 주문의 환불이 반복되면 한 번만 적립하고 기존 내역 ID를 돌려준다")
    void refund_sameOrderTwice_appliesOnce() {
        Long first = service.createPointHistory(request(PointHistoryType.REFUND, 10L));
        Long second = service.createPointHistory(request(PointHistoryType.REFUND, 10L));

        assertThat(second).isEqualTo(first);
        assertThat(user.getPoint()).isEqualByComparingTo("1300");
        assertThat(histories).hasSize(1);
    }

    @Test
    @DisplayName("같은 주문의 사용 내역이나 다른 주문의 환불은 환불을 막지 않는다")
    void refund_otherHistories_doNotBlock() {
        service.createPointHistory(request(PointHistoryType.USE, 10L));
        service.createPointHistory(request(PointHistoryType.REFUND, 11L));
        service.createPointHistory(request(PointHistoryType.REFUND, 10L));

        assertThat(user.getPoint()).isEqualByComparingTo("1300");
    }

    private PointHistoryDto request(PointHistoryType type, Long orderId) {
        return new PointHistoryDto(1L, orderId, BigDecimal.valueOf(300), type.getType(), "d");
    }
}
