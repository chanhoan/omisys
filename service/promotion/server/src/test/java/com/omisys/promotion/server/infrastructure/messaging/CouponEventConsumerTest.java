package com.omisys.promotion.server.infrastructure.messaging;

import com.omisys.common.domain.entity.KafkaTopicConstant;
import com.omisys.promotion.server.application.service.UserService;
import com.omisys.promotion.server.domain.model.Coupon;
import com.omisys.promotion.server.domain.repository.CouponRepository;
import com.omisys.promotion.server.domain.repository.UserCouponRepository;
import com.omisys.promotion.server.exception.PromotionErrorCode;
import com.omisys.promotion.server.exception.PromotionException;
import com.omisys.promotion.server.infrastructure.configuration.KafkaErrorHandlerConfig;
import com.omisys.user_dto.infrastructure.UserDto;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.quality.Strictness;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.kafka.listener.MessageListenerContainer;
import com.omisys.promotion.server.application.service.CouponInternalService;
import com.omisys.promotion.server.application.service.DistributedLockComponent;
import com.omisys.promotion.server.presentation.request.CouponRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CouponEventConsumerTest {

    @Mock private CouponInternalService couponInternalService;
    @Mock private DistributedLockComponent lockComponent;

    @InjectMocks private CouponEventConsumer consumer;

    @Test
    @DisplayName("handleCouponIssue: lockComponent.execute 호출 + Runnable 내부에서 provideEventCouponInternal 호출 보장")
    void handleCouponIssue_calls_lock_and_executes_internal_logic_inside_runnable() {
        // given
        Long userId = 1L;
        Long couponId = 10L;
        CouponRequest.Event event = new CouponRequest.Event(userId, couponId);

        /**
         * 핵심 포인트:
         * - unit test에서 '진짜 분산락'을 잡을 필요는 없음
         * - 대신 execute()가 Runnable을 실행하도록 doAnswer로 스텁하면,
         *   "락 내부에서 비즈니스 로직이 실행되는 구조"를 재현 가능
         */
        doAnswer(invocation -> {
            Runnable logic = invocation.getArgument(3, Runnable.class);
            logic.run(); // 락 내부 로직 실행
            return null;
        }).when(lockComponent).execute(anyString(), anyLong(), anyLong(), any(Runnable.class));

        // when
        consumer.handleCouponIssue(event);

        // then
        // 1) 락 호출 파라미터(락 이름/timeout) 검증
        verify(lockComponent).execute(
                eq("couponProvideLock_%s".formatted(couponId)),
                eq(3000L),
                eq(3000L),
                any(Runnable.class)
        );

        // 2) Runnable 내부에서 내부 서비스가 호출되는지 검증
        verify(couponInternalService).provideEventCouponInternal(userId, couponId);

        // (옵션) 불필요한 추가 호출이 없었는지 방어
        verifyNoMoreInteractions(couponInternalService);
    }

    // ── 실제 consumer + service + lock + error handler 조합 (브로커 없음) ──────────

    @ParameterizedTest
    @CsvSource({"0,false", "5,true"})
    @DisplayName("비즈니스 거절(매진, 중복/재전달)은 에러 핸들러까지 올라가지 않는다")
    void businessRejection_isNotPropagated(int quantity, boolean alreadyIssued) {
        Pipeline p = new Pipeline();
        when(p.userService.getUserByUserId(1L)).thenReturn(mock(UserDto.class));
        Coupon coupon = mock(Coupon.class, withSettings().strictness(Strictness.LENIENT));
        when(coupon.getQuantity()).thenReturn(quantity);
        when(coupon.getEndDate()).thenReturn(Timestamp.from(Instant.now().plusSeconds(60)));
        lenient().when(p.couponRepository.findById(10L)).thenReturn(Optional.of(coupon));
        lenient().when(p.userCouponRepository.existsByUserIdAndCouponId(1L, 10L)).thenReturn(alreadyIssued);

        assertThatCode(() -> p.consumer.handleCouponIssue(new CouponRequest.Event(1L, 10L)))
                .doesNotThrowAnyException();

        verify(p.userCouponRepository, never()).save(any());
    }

    @Test
    @DisplayName("사용자 조회 실패(5xx PromotionException)는 전파되어 에러 핸들러가 재시도한다")
    @SuppressWarnings("unchecked")
    void infrastructureFailure_isRetried() throws Exception {
        Pipeline p = new Pipeline();
        when(p.userService.getUserByUserId(1L))
                .thenThrow(new PromotionException(PromotionErrorCode.INTERNAL_SERVER_ERROR));
        KafkaTemplate<String, Object> template = mock(KafkaTemplate.class);
        var handler = new KafkaErrorHandlerConfig(template).defaultErrorHandler();

        Throwable failure = catchThrowable(
                () -> p.consumer.handleCouponIssue(new CouponRequest.Event(1L, 10L)));
        assertThat(failure).isInstanceOf(PromotionException.class);

        boolean recovered = handler.handleOne(
                new ListenerExecutionFailedException("listener failed", (Exception) failure),
                new ConsumerRecord<>(KafkaTopicConstant.PROVIDE_EVENT_COUPON, 0, 0L, "k", "v"),
                mock(Consumer.class),
                mock(MessageListenerContainer.class));

        assertThat(recovered).isFalse(); // 아직 DLT 아님 → 재시도
        verify(template, never()).send(any(ProducerRecord.class));
    }

    private static class Pipeline {
        final UserCouponRepository userCouponRepository = mock(UserCouponRepository.class);
        final CouponRepository couponRepository = mock(CouponRepository.class);
        final UserService userService = mock(UserService.class);
        final CouponEventConsumer consumer;

        Pipeline() {
            RedissonClient redisson = mock(RedissonClient.class);
            RLock lock = mock(RLock.class);
            when(redisson.getLock(anyString())).thenReturn(lock);
            try {
                when(lock.tryLock(anyLong(), anyLong(), any())).thenReturn(true);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            consumer = new CouponEventConsumer(
                    new CouponInternalService(userCouponRepository, couponRepository, userService),
                    new DistributedLockComponent(redisson));
        }
    }
}

