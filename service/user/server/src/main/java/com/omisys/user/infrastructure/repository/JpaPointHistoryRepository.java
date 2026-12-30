package com.omisys.user.infrastructure.repository;

import com.omisys.user.domain.model.PointHistory;
import com.omisys.user.domain.model.vo.PointHistoryType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface JpaPointHistoryRepository extends JpaRepository<PointHistory, Long> {

    Page<PointHistory> findAllByUserId(Long userId, Pageable pageable);

    Optional<PointHistory> findFirstByUserIdAndOrderIdAndType(Long userId, Long orderId, PointHistoryType type);

}
