package com.omisys.user.application.service;

import com.omisys.user.domain.model.PointHistory;
import com.omisys.user.domain.model.User;
import com.omisys.user.domain.repository.PointHistoryRepository;
import com.omisys.user.domain.repository.UserRepository;
import com.omisys.user.exception.UserErrorCode;
import com.omisys.user.exception.UserException;
import com.omisys.user.infrastructure.repository.JpaUserRepository;
import com.omisys.user_dto.infrastructure.PointHistoryDto;
import jakarta.persistence.LockModeType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.jpa.repository.Lock;

import java.math.BigDecimal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PointHistoryInternalServiceTest {

    @Mock private UserRepository userRepository;
    @Mock private PointHistoryRepository pointHistoryRepository;

    @InjectMocks private PointHistoryInternalService service;

    private final User user = mock(User.class);

    private void givenUser(String balance) {
        when(user.getId()).thenReturn(1L);
        when(user.getPoint()).thenReturn(new BigDecimal(balance));
        when(userRepository.findById(1L)).thenReturn(Optional.of(user));
        when(userRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(user));
        when(pointHistoryRepository.save(any())).thenReturn(mock(PointHistory.class));
    }

    private PointHistoryDto request(String amount, String type) {
        return new PointHistoryDto(1L, 2L, new BigDecimal(amount), type, "test");
    }

    @Test
    @DisplayName("사용: 잔액보다 많으면 INSUFFICIENT_POINTS, 잔액 불변")
    void use_insufficientBalance() {
        givenUser("100");

        assertThatThrownBy(() -> service.createPointHistory(request("101", "사용")))
                .isInstanceOfSatisfying(UserException.class, e ->
                        assertThat(e.getErrorCode()).isEqualTo(UserErrorCode.INSUFFICIENT_POINTS));

        verify(user, never()).updatePoint(any());
        verify(pointHistoryRepository, never()).save(any());
    }

    @Test
    @DisplayName("사용: 잔액 전액은 허용")
    void use_exactBalance() {
        givenUser("100");

        service.createPointHistory(request("100", "사용"));

        verify(user).updatePoint(BigDecimal.ZERO);
    }

    @ParameterizedTest
    @CsvSource({"사용", "적립", "환불"})
    @DisplayName("음수 금액은 거절")
    void negativeAmount(String type) {
        givenUser("100");

        assertThatThrownBy(() -> service.createPointHistory(request("-1", type)))
                .isInstanceOfSatisfying(UserException.class, e ->
                        assertThat(e.getErrorCode()).isEqualTo(UserErrorCode.INVALID_POINT_AMOUNT));

        verify(user, never()).updatePoint(any());
    }

    @ParameterizedTest
    @CsvSource({"사용", "적립", "환불"})
    @DisplayName("잔액 변경은 잠금 조회한 사용자에 대해 수행")
    void balanceChange_locksUser(String type) {
        givenUser("100");

        service.createPointHistory(request("1", type));

        verify(userRepository).findByIdForUpdate(1L);
        verify(userRepository, never()).findById(1L);
    }

    @Test
    @DisplayName("롤백도 사용자를 잠그고 잔액을 변경")
    void rollback_locksUser() {
        givenUser("100");
        PointHistory history = mock(PointHistory.class);
        when(history.getUser()).thenReturn(user);
        when(history.getPoint()).thenReturn(BigDecimal.TEN);
        when(pointHistoryRepository.findById(5L)).thenReturn(Optional.of(history));

        service.rollbackPointHistory(5L);

        verify(userRepository).findByIdForUpdate(1L);
        verify(user).updatePoint(new BigDecimal("110"));
    }

    @Test
    @DisplayName("findByIdForUpdate: PESSIMISTIC_WRITE 잠금")
    void lockedFinder_usesPessimisticWrite() throws Exception {
        Lock lock = JpaUserRepository.class.getMethod("findByIdForUpdate", Long.class)
                .getAnnotation(Lock.class);
        assertThat(lock).isNotNull();
        assertThat(lock.value()).isEqualTo(LockModeType.PESSIMISTIC_WRITE);
    }
}
