package org.studieojavry.gateway.config

import io.github.resilience4j.bulkhead.ThreadPoolBulkheadConfig
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig
import io.github.resilience4j.timelimiter.TimeLimiterConfig
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JCircuitBreakerFactory
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JConfigBuilder
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4jBulkheadConfigurationBuilder
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4jBulkheadProvider
import org.springframework.cloud.client.circuitbreaker.Customizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Duration

/**
 * 모든 게이트웨이 라우트의 CircuitBreaker / TimeLimiter / Bulkhead 기본 정책.
 * 라우트별 override 가 필요하면 yml 의 filter args 또는 별도 Customizer.
 *
 * CircuitBreaker 정책 요지:
 *  - 슬라이딩 윈도우 20개 호출 중 50% 실패 → OPEN
 *  - OPEN 상태 30초 → HALF_OPEN 시도
 *  - HALF_OPEN 에서 5건 시도 → 성공률 따라 CLOSED/OPEN 결정
 *  - TimeLimiter: 기본 10초. 단, **비핵심·빠른 라우트(insight grass/kpis, noti 알림)는 4초로 단축** —
 *    정상 p95 가 ~100ms 라 4초면 충분하고, 죽은 다운스트림을 빨리 끊어 bulkhead 점유 시간을 줄인다.
 *    publish 는 PDF 풀 렌더가 수초 걸려 제외(10초 유지), core/iam 도 10초 유지.
 *
 * Bulkhead 정책(왜 필요한가 — stg 장애주입 실측 2026-12-17):
 *  - 이전엔 TimeLimiter 가 **단일 공유 cached thread pool**(unbounded)에서 돌아,
 *    한 다운스트림(예: insight)이 죽으면 그 라우트로 가는 요청이 각 10초씩 스레드를 점유.
 *    1 vCPU 게이트웨이가 포화되어 **무관한 라우트(core)까지 cascade 로 실패**(p95 10초).
 *  - 라우트별 ThreadPoolBulkhead 로 **전용 스레드풀 + 큐**를 두어 격리한다.
 *    죽은 다운스트림은 자기 풀/큐만 채우고(가득 차면 BulkheadFullException → 즉시 fallback 503),
 *    다른 라우트의 풀은 건드리지 못한다. 총 동시성도 유한하게 묶여 1 vCPU 를 보호.
 *  - core/iam(사용자 CRUD·인증)은 넉넉히, noti/insight/publish(2차·보강)는 기본값으로.
 */
@Configuration
class ResilienceConfig {

    // 모든 라우트 공통 CircuitBreaker 정책(실패율 기반 OPEN). TimeLimiter 만 라우트별로 다르다.
    private val circuitBreakerConfig: CircuitBreakerConfig =
        CircuitBreakerConfig.custom()
            .slidingWindowSize(20)
            .failureRateThreshold(50f)
            .waitDurationInOpenState(Duration.ofSeconds(30))
            .permittedNumberOfCallsInHalfOpenState(5)
            .minimumNumberOfCalls(10)
            .build()

    private fun timeLimiter(seconds: Long): TimeLimiterConfig =
        TimeLimiterConfig.custom().timeoutDuration(Duration.ofSeconds(seconds)).build()

    @Bean
    fun defaultCircuitBreakerCustomizer(): Customizer<Resilience4JCircuitBreakerFactory> = Customizer { factory ->
        // 기본: core / iam / publish → 10초. (publish 는 PDF 풀 렌더가 수초 걸려 단축 불가.)
        factory.configureDefault { id ->
            Resilience4JConfigBuilder(id)
                .circuitBreakerConfig(circuitBreakerConfig)
                .timeLimiterConfig(timeLimiter(10))
                .build()
        }
        // 비핵심·빠른 라우트(insight grass/kpis, noti 알림) → 4초로 단축(fail-fast). CB 정책은 동일.
        factory.configure(
            { builder -> builder.circuitBreakerConfig(circuitBreakerConfig).timeLimiterConfig(timeLimiter(4)) },
            "insightApiCB", "notiApiCB",
        )
    }

    /**
     * 라우트별 ThreadPoolBulkhead. provider 가 CB 팩토리에 주입되어, CB id 별로
     * 전용 스레드풀에서 다운스트림 호출을 실행 → 라우트 간 스레드 격리.
     * 풀(core→max)이 바쁘고 큐까지 차면 BulkheadFullException 으로 **빠르게** 거절(fallback 503).
     */
    @Bean
    fun bulkheadCustomizer(): Customizer<Resilience4jBulkheadProvider> = Customizer { provider ->
        // 기본(noti / insight / publish): 보강·2차 트래픽. 버스트 최대 16 스레드 + 큐 16(=32 거절선).
        // core(상주)는 작게 — 1 vCPU·메모리 제한 pod 라 idle 스레드 풋프린트를 낮게.
        provider.configureDefault { _ ->
            Resilience4jBulkheadConfigurationBuilder()
                .threadPoolBulkheadConfig(threadPool(core = 4, max = 16, queue = 16))
                .build()
        }
        // 핵심(core / iam): 사용자 CRUD·인증. 버스트 최대 24 + 큐 24(=48 거절선).
        provider.configure(
            { builder -> builder.threadPoolBulkheadConfig(threadPool(core = 8, max = 24, queue = 24)) },
            "coreApiCB", "iamApiCB",
        )
    }

    private fun threadPool(core: Int, max: Int, queue: Int): ThreadPoolBulkheadConfig =
        ThreadPoolBulkheadConfig.custom()
            .coreThreadPoolSize(core)
            .maxThreadPoolSize(max)
            .queueCapacity(queue)
            .keepAliveDuration(Duration.ofSeconds(30))
            .build()
}
