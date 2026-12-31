package com.omisys.payment.server.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.omisys.common.domain.entity.KafkaTopicConstant;
import com.omisys.payment.payment_dto.dto.PaymentInternalDto.Checkout;
import com.omisys.payment.payment_dto.dto.PaymentInternalDto.SettleResult;
import com.omisys.payment.server.application.service.FakeToss.Reply;
import com.omisys.payment.server.domain.model.Payment;
import com.omisys.payment.server.domain.model.PaymentState;
import com.omisys.payment.server.domain.model.outbox.OutboxEvent;
import com.omisys.payment.server.domain.repository.OutboxEventRepository;
import com.omisys.payment.server.domain.repository.PaymentHistoryRepository;
import com.omisys.payment.server.domain.repository.PaymentRepository;
import com.omisys.payment.server.exception.PaymentErrorCode;
import com.omisys.payment.server.exception.PaymentException;
import com.omisys.payment.server.infrastructure.client.TossStatusClient;
import com.omisys.payment.server.presentation.request.PaymentRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** 결제 행의 상태가 결제·취소·만료 사이의 심판 역할을 하는지 확인한다. */
class PaymentSettlementTest {

    private final PaymentRepository paymentRepository = mock(PaymentRepository.class);
    private final PaymentHistoryRepository historyRepository = mock(PaymentHistoryRepository.class);
    private final OutboxEventRepository outboxRepository = mock(OutboxEventRepository.class);
    private final Payment payment = payment(1L, "key1");

    private FakeToss toss;
    private PaymentService paymentService;
    private PaymentInternalService internalService;

    @BeforeEach
    void setUp() throws Exception {
        toss = new FakeToss();
        RestTemplateBuilder builder = new RestTemplateBuilder();
        TossStatusClient statusClient = new TossStatusClient(builder);
        ReflectionTestUtils.setField(statusClient, "originalKey", "k");
        ReflectionTestUtils.setField(statusClient, "tossPaymentUrl", toss.baseUrl());
        paymentService = new PaymentService(paymentRepository, historyRepository, outboxRepository, builder,
                new ObjectMapper(), statusClient);
        ReflectionTestUtils.setField(paymentService, "originalKey", "k");
        ReflectionTestUtils.setField(paymentService, "tossPaymentUrl", toss.baseUrl());
        internalService = new PaymentInternalService(paymentRepository, historyRepository, builder,
                paymentService, statusClient);
        ReflectionTestUtils.setField(internalService, "originalKey", "k");
        ReflectionTestUtils.setField(internalService, "tossPaymentsUrl", toss.baseUrl());
        ReflectionTestUtils.setField(internalService, "FAIL_URL", "http://fail");

        when(paymentRepository.findByPaymentKeyForUpdate("key1")).thenReturn(Optional.of(payment));
        when(paymentRepository.findAllByOrderIdForUpdate(10L)).thenReturn(List.of(payment));
    }

    @AfterEach
    void tearDown() {
        toss.close();
    }

    // ── paymentSuccess ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("paymentSuccess: 이미 PAYMENT면 승인·이벤트·이력 없이 성공으로 응답한다")
    void success_alreadyPaid_isIdempotent() {
        payment.setState(PaymentState.PAYMENT);

        assertThat(paymentService.paymentSuccess("key1").getOrderId()).isEqualTo(10L);

        assertThat(toss.calls).isEmpty();
        verifyNoInteractions(historyRepository, outboxRepository);
    }

    @ParameterizedTest
    @EnumSource(value = PaymentState.class, names = {"PENDING", "PAYMENT"}, mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("paymentSuccess: 취소된 결제는 Toss 승인을 호출하기 전에 거절한다")
    void success_notPayable_isRejectedBeforeConfirm(PaymentState state) {
        payment.setState(state);

        assertCode(() -> paymentService.paymentSuccess("key1"), PaymentErrorCode.PAYMENT_NOT_PAYABLE);

        assertThat(toss.calls).isEmpty();
        assertThat(payment.getState()).isEqualTo(state);
    }

    @Test
    @DisplayName("paymentSuccess 재시도: Toss가 이미 승인한 결제면 상태를 조회해 완료 처리한다")
    void success_alreadyProcessedAtToss_completes() {
        toss.confirm = Reply.error(400, "ALREADY_PROCESSED_PAYMENT");
        toss.lookup = Reply.status("DONE");

        paymentService.paymentSuccess("key1");

        assertCompletedOnce();
    }

    @Test
    @DisplayName("paymentSuccess: 승인이 거절되고 Toss 상태도 DONE이 아니면 결제 완료로 만들지 않는다")
    void success_declined_changesNothing() {
        toss.confirm = Reply.error(403, "REJECT_CARD_PAYMENT");
        toss.lookup = Reply.status("ABORTED");

        assertThatThrownBy(() -> paymentService.paymentSuccess("key1")).isInstanceOf(PaymentException.class);

        assertUntouched();
    }

    // ── cancel ──────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("cancel: 미결제 세션은 Toss 취소 없이 CANCEL로 닫고, 늦게 온 성공 콜백은 승인 전에 거절된다")
    void cancel_unpaid_closesLocally_andRefusesLateSuccess() {
        assertThat(cancel()).isEqualTo(SettleResult.UNPAID);

        assertThat(payment.getState()).isEqualTo(PaymentState.CANCEL);
        assertCode(() -> paymentService.paymentSuccess("key1"), PaymentErrorCode.PAYMENT_NOT_PAYABLE);
        assertThat(toss.calls).containsExactly("lookup");
    }

    @Test
    @DisplayName("cancel: 우리 쪽은 PENDING이어도 Toss가 DONE이면 환불한다")
    void cancel_pendingButPaidAtToss_refunds() {
        toss.lookup = Reply.status("DONE");

        assertThat(cancel()).isEqualTo(SettleResult.CANCELED);

        assertThat(toss.calls).containsExactly("lookup", "cancel");
        assertThat(payment.getState()).isEqualTo(PaymentState.CANCEL);
        verify(historyRepository).save(any());
    }

    @Test
    @DisplayName("cancel: 이미 CANCEL이면 Toss 호출 없이 성공한다")
    void cancel_alreadyCanceled_isIdempotent() {
        payment.setState(PaymentState.CANCEL);

        assertThat(cancel()).isEqualTo(SettleResult.CANCELED);

        assertThat(toss.calls).isEmpty();
        verifyNoInteractions(historyRepository);
    }

    @Test
    @DisplayName("cancel: Toss는 환불했지만 우리 커밋만 실패했던 결제는 재시도에서 취소로 맞춘다")
    void cancel_alreadyCanceledAtToss_succeeds() {
        payment.setState(PaymentState.PAYMENT);
        toss.cancel = Reply.error(400, "ALREADY_CANCELED_PAYMENT");

        assertThat(cancel()).isEqualTo(SettleResult.CANCELED);

        assertThat(payment.getState()).isEqualTo(PaymentState.CANCEL);
    }

    @Test
    @DisplayName("cancel: 환불이 거절되면 실패하고 상태를 바꾸지 않는다")
    void cancel_refundRejected_fails() {
        payment.setState(PaymentState.PAYMENT);
        toss.cancel = Reply.error(403, "NOT_CANCELABLE_PAYMENT");

        assertThatThrownBy(this::cancel).isInstanceOf(PaymentException.class);

        assertThat(payment.getState()).isEqualTo(PaymentState.PAYMENT);
        verifyNoInteractions(historyRepository);
    }

    @Test
    @DisplayName("cancel: 주문에 결제 행이 여러 개면 모두 정리한다")
    void cancel_duplicateRows_settlesAll() {
        Payment second = payment(2L, "key2");
        second.setState(PaymentState.PAYMENT);
        when(paymentRepository.findAllByOrderIdForUpdate(10L)).thenReturn(List.of(payment, second));

        assertThat(cancel()).isEqualTo(SettleResult.CANCELED);

        assertThat(List.of(payment, second)).allMatch(p -> p.getState() == PaymentState.CANCEL);
        assertThat(toss.calls).containsExactly("lookup", "cancel");
    }

    // ── expire ──────────────────────────────────────────────────────────────────

    @ParameterizedTest
    @ValueSource(strings = {"READY", "EXPIRED", "ABORTED", "CANCELED"})
    @DisplayName("expire: 문서화된 미결제 상태면 결제를 닫는다")
    void expire_unpaidStatus_closes(String status) {
        toss.lookup = Reply.status(status);

        assertThat(internalService.expirePayment(10L)).isEqualTo(SettleResult.UNPAID);

        assertThat(payment.getState()).isEqualTo(PaymentState.CANCEL);
        verifyNoInteractions(outboxRepository);
    }

    @Test
    @DisplayName("expire: 404 NOT_FOUND_PAYMENT는 확정된 미결제로 본다")
    void expire_notFoundPayment_closes() {
        toss.lookup = Reply.error(404, "NOT_FOUND_PAYMENT");

        assertThat(internalService.expirePayment(10L)).isEqualTo(SettleResult.UNPAID);

        assertThat(payment.getState()).isEqualTo(PaymentState.CANCEL);
    }

    @Test
    @DisplayName("expire: Toss가 DONE이면 취소하지 않고 결제 완료로 맞춘다")
    void expire_paidAtToss_completes() {
        toss.lookup = Reply.status("DONE");

        assertThat(internalService.expirePayment(10L)).isEqualTo(SettleResult.PAID);

        assertCompletedOnce();
    }

    @Test
    @DisplayName("expire: 이미 PAYMENT면 이벤트를 다시 내지 않고 PAID를 돌려준다")
    void expire_alreadyPaid_reportsPaid() {
        payment.setState(PaymentState.PAYMENT);

        assertThat(internalService.expirePayment(10L)).isEqualTo(SettleResult.PAID);

        assertThat(toss.calls).isEmpty();
        verifyNoInteractions(historyRepository, outboxRepository);
    }

    @Test
    @DisplayName("expire: 이미 취소된 결제는 CANCELED, 결제 행이 없으면 NOT_FOUND")
    void expire_canceledOrMissing() {
        payment.setState(PaymentState.CANCEL);

        assertThat(internalService.expirePayment(10L)).isEqualTo(SettleResult.CANCELED);
        assertThat(internalService.expirePayment(11L)).isEqualTo(SettleResult.NOT_FOUND);
    }

    @Test
    @DisplayName("결제창을 다시 연 주문도 결제된 적이 없으면 만료·취소 결과는 UNPAID다")
    void settle_afterReissue_isUnpaid() {
        Payment reissued = payment(2L, "key2");
        for (PaymentState last : List.of(PaymentState.PENDING, PaymentState.FAILED)) {
            payment.setState(PaymentState.FAILED);
            when(paymentRepository.findAllByOrderIdForUpdate(10L)).thenReturn(List.of(payment, reissued));
            reissued.setState(last);
            assertThat(internalService.expirePayment(10L)).isEqualTo(SettleResult.UNPAID);
            reissued.setState(last);
            assertThat(cancel()).isEqualTo(SettleResult.UNPAID);
        }
        assertThat(payment.getState()).isEqualTo(PaymentState.FAILED);
        assertThat(toss.calls).containsOnly("lookup");
    }

    // ── checkout (결제창 다시 열기) ───────────────────────────────────────────────

    @Test
    @DisplayName("checkout: 아직 쓸 수 있는 세션은 새로 만들지 않고 그대로 돌려준다")
    void checkout_ready_isReused() {
        toss.lookup = Reply.ready("https://toss/old");

        assertCheckout(checkout(), "https://toss/old");

        assertThat(toss.calls).containsExactly("lookup");
        assertUntouched();
    }

    static Stream<Reply> deadSessions() {
        return Stream.of(Reply.status("EXPIRED"), Reply.status("ABORTED"), Reply.status("CANCELED"),
                Reply.error(404, "NOT_FOUND_PAYMENT"),
                // 주소를 모르는 세션은 열어 줄 수 없으니 우리 쪽에서 닫고 새로 만든다
                Reply.status("READY"));
    }

    @ParameterizedTest
    @MethodSource("deadSessions")
    @DisplayName("checkout: 쓸 수 없는 세션은 닫고 새 세션을 만든다")
    void checkout_deadSession_createsNew(Reply reply) {
        toss.lookup = reply;

        assertCheckout(checkout(), "https://toss/new");

        assertThat(payment.getState()).isEqualTo(PaymentState.FAILED);
        assertCode(() -> paymentService.paymentSuccess("key1"), PaymentErrorCode.PAYMENT_NOT_PAYABLE);
        ArgumentCaptor<Payment> created = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).save(created.capture());
        assertThat(created.getValue().getPaymentKey()).isEqualTo("new-key");
        assertThat(created.getValue().getState()).isEqualTo(PaymentState.PENDING);
        assertThat(created.getValue().getOrderId()).isEqualTo(10L);
        assertThat(created.getValue().getAmount()).isEqualTo(10000L);
    }

    @Test
    @DisplayName("checkout: 닫힌 세션만 있으면 Toss 조회 없이 새 세션을 만든다")
    void checkout_onlyClosedRows_createsNew() {
        payment.setState(PaymentState.FAILED);

        assertCheckout(checkout(), "https://toss/new");

        assertThat(toss.calls).containsExactly("create");
    }

    @Test
    @DisplayName("checkout: Toss에서 이미 결제됐으면 결제 완료로 맞추고 새 세션을 만들지 않는다")
    void checkout_paidAtToss_settles() {
        toss.lookup = Reply.status("DONE");

        assertThat(checkout().isPayable()).isFalse();

        assertCompletedOnce();
        assertThat(toss.calls).containsExactly("lookup");
    }

    @Test
    @DisplayName("checkout: 결제된 행이 하나라도 있으면 나머지 세션을 닫고 결제할 수 없다고 답한다")
    void checkout_anyRowPaid_closesOthers() {
        Payment paid = payment(2L, "key2");
        paid.setState(PaymentState.PAYMENT);
        when(paymentRepository.findAllByOrderIdForUpdate(10L)).thenReturn(List.of(payment, paid));
        toss.lookup = Reply.ready("https://toss/old");

        assertThat(checkout().isPayable()).isFalse();
        assertThat(checkout().getCheckoutUrl()).isNull();

        assertThat(payment.getState()).isEqualTo(PaymentState.FAILED);
        assertThat(paid.getState()).isEqualTo(PaymentState.PAYMENT);
        assertThat(toss.calls).doesNotContain("create");
    }

    @Test
    @DisplayName("checkout: 취소가 시작돼 결제가 CANCEL인 주문은 포인트·재고가 이미 풀렸을 수 있어 다시 결제받지 않는다")
    void checkout_cancelStarted_isNotPayable() {
        payment.setState(PaymentState.CANCEL);

        assertThat(checkout().isPayable()).isFalse();

        assertThat(toss.calls).isEmpty();
        verify(paymentRepository, never()).save(any());
    }

    @Test
    @DisplayName("checkout: 열린 세션이 여러 개면 하나만 남긴다")
    void checkout_severalReady_keepsOne() {
        Payment second = payment(2L, "key2");
        when(paymentRepository.findAllByOrderIdForUpdate(10L)).thenReturn(List.of(payment, second));
        toss.lookupByKey.put("key1", Reply.ready("https://toss/1"));
        toss.lookupByKey.put("key2", Reply.ready("https://toss/2"));

        String url = checkout().getCheckoutUrl();

        assertThat(url).isEqualTo("https://toss/2");
        assertThat(payment.getState()).isEqualTo(PaymentState.FAILED);
        assertThat(second.getState()).isEqualTo(PaymentState.PENDING);
        assertThat(toss.calls).doesNotContain("create");
    }

    @ParameterizedTest
    @MethodSource("undetermined")
    @DisplayName("checkout: Toss 상태가 불확실하면 새 세션을 만들지 않고 실패한다")
    void checkout_undetermined_fails(Reply reply) {
        toss.lookup = reply;

        assertCode(this::checkout, PaymentErrorCode.PAYMENT_STATUS_UNKNOWN);

        assertUntouched();
        assertThat(toss.calls).containsOnly("lookup");
    }

    @Test
    @DisplayName("checkout: 새 세션 생성이 실패하면 예외로 끝나고, 결제 행이 없는 주문은 거절한다")
    void checkout_createFails_orNoRow() {
        toss.lookup = Reply.status("EXPIRED");
        toss.create = Reply.error(500, "FAILED_PAYMENT_INTERNAL_SYSTEM_PROCESSING");
        assertThatThrownBy(this::checkout).isInstanceOf(PaymentException.class);

        when(paymentRepository.findAllByOrderIdForUpdate(10L)).thenReturn(List.of());
        assertCode(this::checkout, PaymentErrorCode.PAYMENT_NOT_FOUND);
        verify(paymentRepository, never()).save(any());
    }

    @Test
    @DisplayName("결제 조회: 결제 행이 여럿이면 결제된 행, 없으면 가장 최근 세션을 보여준다")
    void getPayment_severalRows() {
        Payment second = payment(2L, "key2");
        when(paymentRepository.findAllByOrderId(10L)).thenReturn(List.of(payment, second));

        payment.setState(PaymentState.FAILED);
        assertThat(internalService.getPaymentAndHistoryByOrderId(10L).getPaymentId()).isEqualTo(2L);

        payment.setState(PaymentState.PAYMENT);
        assertThat(internalService.getPaymentAndHistoryByOrderId(10L).getPaymentId()).isEqualTo(1L);

        payment.setState(PaymentState.CANCEL);
        second.setState(PaymentState.FAILED);
        assertThat(internalService.getPaymentAndHistoryByOrderId(10L).getPaymentId()).isEqualTo(1L);
    }

    // ── 상태를 확정할 수 없으면 아무것도 바꾸지 않는다 ───────────────────────────────

    static Stream<Reply> undetermined() {
        return Stream.of(
                Reply.error(500, "FAILED_PAYMENT_INTERNAL_SYSTEM_PROCESSING"),
                Reply.of(503, ""),
                Reply.error(401, "UNAUTHORIZED_KEY"),
                Reply.error(403, "FORBIDDEN_CONSECUTIVE_REQUEST"),
                Reply.error(404, "NOT_FOUND"),
                Reply.of(404, "<html>no route</html>"),
                Reply.of(200, "not json"),
                Reply.of(200, ""),
                Reply.of(200, "{}"),
                Reply.status("SOMETHING_NEW"),
                // 승인이 진행 중이거나 돈 일부가 이미 움직였을 수 있는 상태
                Reply.status("IN_PROGRESS"),
                Reply.status("WAITING_FOR_DEPOSIT"),
                Reply.status("PARTIAL_CANCELED"));
    }

    @ParameterizedTest
    @MethodSource("undetermined")
    @DisplayName("Toss 상태가 불확실하면 만료도 취소도 실패하고 아무것도 바뀌지 않는다")
    void undeterminedStatus_defers(Reply reply) {
        toss.lookup = reply;

        assertCode(() -> internalService.expirePayment(10L), PaymentErrorCode.PAYMENT_STATUS_UNKNOWN);
        assertCode(this::cancel, PaymentErrorCode.PAYMENT_STATUS_UNKNOWN);

        assertUntouched();
        assertThat(toss.calls).containsOnly("lookup");
    }

    @Test
    @DisplayName("Toss 조회가 응답하지 않으면 타임아웃 후 실패하고 아무것도 바뀌지 않는다")
    void lookupTimeout_defers() {
        toss.lookup = new Reply(200, "{\"status\":\"READY\"}", 8_000);

        assertCode(() -> internalService.expirePayment(10L), PaymentErrorCode.PAYMENT_STATUS_UNKNOWN);

        assertUntouched();
    }

    @Test
    @DisplayName("Toss에 연결할 수 없으면 실패하고 아무것도 바뀌지 않는다")
    void connectionRefused_defers() {
        toss.close();

        assertCode(() -> internalService.expirePayment(10L), PaymentErrorCode.PAYMENT_STATUS_UNKNOWN);

        assertUntouched();
    }

    @ParameterizedTest
    @CsvSource({"CANCEL,0", "PAYMENT,0", "PENDING,1"})
    @DisplayName("mock 성공 콜백도 PENDING일 때만 결제를 완료한다")
    void mockSuccess_onlyFromPending(PaymentState state, int events) {
        payment.setState(state);

        paymentService.paymentSuccessMock("key1");

        verify(outboxRepository, times(events)).save(any());
    }

    private Checkout checkout() {
        PaymentRequest.Create request = new PaymentRequest.Create();
        request.setUserId(1L);
        request.setOrderId(10L);
        request.setOrderName("O-10");
        request.setAmount(10000L);
        return internalService.checkout(request);
    }

    private static void assertCheckout(Checkout checkout, String url) {
        assertThat(checkout.isPayable()).isTrue();
        assertThat(checkout.getCheckoutUrl()).isEqualTo(url);
    }

    private SettleResult cancel() {
        PaymentRequest.Cancel request = new PaymentRequest.Cancel();
        request.setOrderId(10L);
        request.setCancelReason("reason");
        return internalService.cancelPayment(request);
    }

    private void assertCompletedOnce() {
        assertThat(payment.getState()).isEqualTo(PaymentState.PAYMENT);
        verify(historyRepository).save(any());
        ArgumentCaptor<OutboxEvent> event = ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outboxRepository).save(event.capture());
        assertThat(event.getValue().getEventType()).isEqualTo(KafkaTopicConstant.PAYMENT_COMPLETED);
        assertThat(event.getValue().getPayload()).contains("\"orderId\":10", "\"paymentId\":1");
    }

    private void assertUntouched() {
        assertThat(payment.getState()).isEqualTo(PaymentState.PENDING);
        verifyNoInteractions(historyRepository, outboxRepository);
    }

    private static void assertCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, PaymentErrorCode code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(PaymentException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(code));
    }

    private static Payment payment(Long id, String key) {
        Payment p = new Payment();
        p.setPaymentId(id);
        p.setOrderId(10L);
        p.setUserId(1L);
        p.setAmount(10000L);
        p.setTossOrderId("order_10_x");
        p.setPaymentKey(key);
        p.setState(PaymentState.PENDING);
        return p;
    }
}
