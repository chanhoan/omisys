package com.omisys.product.application.preorder;

import com.omisys.product.domain.repository.redis.RedisRepository;
import com.omisys.product.exception.ProductErrorCode;
import com.omisys.product.exception.ProductException;
import com.omisys.order.order_dto.dto.PreOrderReservationDto;
import com.omisys.product.infrastructure.utils.PreOrderRedisDto;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import static com.omisys.product.infrastructure.utils.RedisUtils.getRedisKeyOfPreOrder;
import static com.omisys.product.infrastructure.utils.RedisUtils.getRedisKeyOfReservation;

@Service
@RequiredArgsConstructor
public class PreOrderRedisService {

    private final RedisRepository redisRepository;

    public void validateQuantity(PreOrderRedisDto cache, long userId) {
        if (!availableUser(cache.preOrderId(), userId)) {
            throw new ProductException(ProductErrorCode.ALREADY_PREORDER);
        }
        if (!availableQuantity(cache.availableQuantity(), cache.preOrderId())) {
            throw new ProductException(ProductErrorCode.EXCEED_PREORDER_QUANTITY);
        }
    }

    public void preOrder(long preOrderId, long userId, String reservationId) {
        // 슬롯보다 먼저 남긴다. 슬롯만 있고 예약 번호가 없으면 돌려줄 수 없다
        redisRepository.hSet(getRedisKeyOfReservation(preOrderId), Long.toString(userId), reservationId);
        redisRepository.sAdd(getRedisKeyOfPreOrder(preOrderId), Long.toString(userId));
    }

    /** 사전예약 락 안에서 호출한다. 사용자가 이미 슬롯을 다시 잡았으면 예약 번호가 달라 건드리지 않는다. */
    public void release(PreOrderReservationDto reservation) {
        String reservationKey = getRedisKeyOfReservation(reservation.preOrderId());
        String userId = Long.toString(reservation.userId());
        if (!reservation.reservationId().equals(redisRepository.hGet(reservationKey, userId))) {
            return;
        }
        redisRepository.sRem(getRedisKeyOfPreOrder(reservation.preOrderId()), userId);
        redisRepository.hDel(reservationKey, userId);
    }

    public void cancel(String key, long userId) {
        redisRepository.sRem(key, Long.toString(userId));
    }

    private boolean availableUser(long preOrderId, long userId) {
        String key = getRedisKeyOfPreOrder(preOrderId);
        return !redisRepository.sIsMember(key, Long.toString(userId));
    }

    private boolean availableQuantity(int availableQuantity, long preOrderId) {
        String key = getRedisKeyOfPreOrder(preOrderId);
        return availableQuantity > redisRepository.sCard(key);
    }

}
