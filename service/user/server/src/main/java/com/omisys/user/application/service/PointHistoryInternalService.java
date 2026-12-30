package com.omisys.user.application.service;

import com.omisys.user.domain.model.PointHistory;
import com.omisys.user.domain.model.User;
import com.omisys.user.domain.model.vo.PointHistoryType;
import com.omisys.user.domain.repository.PointHistoryRepository;
import com.omisys.user.domain.repository.UserRepository;
import com.omisys.user.exception.UserErrorCode;
import com.omisys.user.exception.UserException;
import com.omisys.user_dto.infrastructure.PointHistoryDto;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Optional;

import static com.omisys.user.exception.UserErrorCode.*;

@Service
@Slf4j
@RequiredArgsConstructor
public class PointHistoryInternalService {

    private final PointHistoryRepository pointHistoryRepository;
    private final UserRepository userRepository;

    @Transactional
    public Long createPointHistory(PointHistoryDto request) {
        if (request.getPoint() == null || request.getPoint().signum() < 0) {
            throw new UserException(UserErrorCode.INVALID_POINT_AMOUNT);
        }

        User user = findUserForUpdate(request.getUserId());

        log.info("Point History Type: {}", request.getType());

        // 주문 취소가 재시도돼도 환불은 한 번만 적용한다. 사용자 행 잠금을 쥔 뒤에 확인해야 동시 요청도 막는다
        if (PointHistoryType.from(request.getType()) == PointHistoryType.REFUND && request.getOrderId() != null) {
            Optional<PointHistory> refunded = pointHistoryRepository.findFirstByUserIdAndOrderIdAndType(
                    request.getUserId(), request.getOrderId(), PointHistoryType.REFUND);
            if (refunded.isPresent()) {
                return refunded.get().getId();
            }
        }

        switch (PointHistoryType.from(request.getType())) {
            case EARN:
            case REFUND:
                handlePointAdd(user, request.getPoint());
                break;
            case USE:
                handlePointUse(user, request.getPoint());
                break;
            default:
                throw new UserException(UserErrorCode.INVALID_POINT_HISTORY_TYPE);
        }
        return pointHistoryRepository.save(PointHistory.create(user, request)).getId();
    }

    @Transactional
    public void rollbackPointHistory(Long pointHistoryId) {

        PointHistory pointHistory = pointHistoryRepository
                .findById(pointHistoryId)
                .orElseThrow(() -> new UserException(POINT_HISTORY_NOT_FOUND));

        handlePointAdd(findUserForUpdate(pointHistory.getUser().getId()), pointHistory.getPoint());
        pointHistoryRepository.rollback(pointHistory);

    }

    // 잔액을 바꾸는 모든 경로는 사용자 행을 잠그고 읽어야 동시 요청이 서로의 변경을 덮어쓰지 않는다.
    private User findUserForUpdate(Long userId) {
        return userRepository
                .findByIdForUpdate(userId)
                .orElseThrow(() -> new UserException(UserErrorCode.USER_NOT_FOUND));
    }

    private void handlePointAdd(User user, BigDecimal point) {
        user.updatePoint(user.getPoint().add(point));
        userRepository.save(user);
    }

    private void handlePointUse(User user, BigDecimal point) {
        if (user.getPoint().compareTo(point) < 0) {
            throw new UserException(UserErrorCode.INSUFFICIENT_POINTS);
        }
        user.updatePoint(user.getPoint().subtract(point));
        userRepository.save(user);
    }
}
