package com.omisys.gateway.server.application;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.ReactiveRedisTemplate;
import org.springframework.data.redis.core.ReactiveSetOperations;
import org.springframework.data.redis.core.ReactiveZSetOperations;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings("unchecked")
class UserQueueServiceTest {

    private final RLock lock = mock(RLock.class);
    private final ReactiveZSetOperations<String, String> zSet = mock(ReactiveZSetOperations.class);
    private final List<Thread> lockThreads = new CopyOnWriteArrayList<>();
    private UserQueueService service;

    @BeforeEach
    void setUp() {
        RedissonClient redissonClient = mock(RedissonClient.class);
        when(redissonClient.getLock("1")).thenReturn(lock);

        ReactiveRedisTemplate<String, String> redis = mock(ReactiveRedisTemplate.class);
        ReactiveSetOperations<String, String> set = mock(ReactiveSetOperations.class);
        when(redis.opsForZSet()).thenReturn(zSet);
        when(redis.opsForSet()).thenReturn(set);
        when(zSet.add(anyString(), anyString(), anyDouble())).thenReturn(Mono.just(true));
        when(set.add(anyString(), any(String[].class))).thenReturn(Mono.just(1L));

        service = new UserQueueService(redis, new DistributedLockComponent(redissonClient));
    }

    @Test
    void 락은_이벤트_루프가_아닌_한_스레드에서_얻고_푼다() throws Exception {
        when(lock.tryLock(anyLong(), anyLong(), any(TimeUnit.class))).thenAnswer(invocation -> {
            lockThreads.add(Thread.currentThread());
            return true;
        });
        when(lock.isHeldByCurrentThread()).thenAnswer(invocation -> lockThreads.contains(Thread.currentThread()));
        doAnswer(invocation -> lockThreads.add(Thread.currentThread())).when(lock).unlock();

        // parallel 은 이벤트 루프처럼 블로킹이 금지된 스레드다.
        var response = service.addToProceedQueue("1").subscribeOn(Schedulers.parallel()).block();

        assertThat(response.getRank()).isZero();
        assertThat(lockThreads).hasSize(2);
        assertThat(lockThreads.get(0)).isSameAs(lockThreads.get(1));
        assertThat(Schedulers.isNonBlockingThread(lockThreads.get(0))).isFalse();
    }

    @Test
    void 락을_얻지_못하면_큐에_넣지_않고_실패한다() throws Exception {
        when(lock.tryLock(anyLong(), anyLong(), any(TimeUnit.class))).thenReturn(false);

        assertThatThrownBy(() -> service.addToProceedQueue("1").block())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("lock 획득 실패");

        verify(zSet, never()).add(anyString(), anyString(), anyDouble());
        verify(lock, never()).unlock();
    }
}
