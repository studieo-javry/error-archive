package org.studieojavry.insightapi.activity.infrastructure.iam

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientResponseException
import org.studieojavry.insightapi.activity.application.port.UserTimezonePort
import java.time.ZoneId
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * iam-api 의 `/internal/users/{id}/preferences` 호출 + 메모리 캐시(60초) + per-user single-flight.
 *
 * 실패/타임아웃/timezone 파싱 실패 시 UTC 반환 — 잔디 일자 계산이 멈추진 않게.
 *
 * single-flight: 캐시 미스 시 같은 userId 에 대해 **한 스레드만** iam 을 호출하고 나머지 동시 호출자는
 * 그 결과를 기다린다. 공개 프로필 잔디는 읽기 폭주 경로라, single-flight 가 없으면 콜드 캐시에 N 개
 * 동시 요청이 몰릴 때 iam-api(단일 레플리카)로 N 번의 동기 호출이 스탬피드처럼 터져 다운스트림을
 * 포화시키고 호출자들의 지연을 끌어올렸다. 캐시 TTL(60초) 안에서는 어차피 한 번만 호출하면 된다.
 */
@Component
class IamUserTimezoneAdapter(
    @Qualifier("iamApiRestClient") private val iamApi: RestClient,
) : UserTimezonePort {

    private val log = KotlinLogging.logger {}
    private val cache = ConcurrentHashMap<Long, Pair<ZoneId, Long>>()
    private val inFlight = ConcurrentHashMap<Long, CompletableFuture<ZoneId>>()
    private val ttlMillis = 60_000L

    override fun fetch(userId: Long): ZoneId {
        val now = System.currentTimeMillis()
        cache[userId]?.let { (zone, fetched) ->
            if (now - fetched < ttlMillis) return zone
        }

        // single-flight: 최초 1 스레드만 loader 가 되고, 동시 진입한 나머지는 그 future 를 공유한다.
        val fresh = CompletableFuture<ZoneId>()
        val leader = inFlight.putIfAbsent(userId, fresh)
        if (leader != null) {
            // 이미 다른 스레드가 조회 중 — 그 결과를 bounded wait 로 기다린다(loader 가 걸려도 무한 대기 X).
            return runCatching { leader.get(FOLLOWER_WAIT_MILLIS, TimeUnit.MILLISECONDS) }
                .getOrDefault(ZoneId.of("UTC"))
        }

        val zone = loadFromIam(userId)
        cache[userId] = zone to System.currentTimeMillis()
        fresh.complete(zone)
        inFlight.remove(userId, fresh)
        return zone
    }

    private fun loadFromIam(userId: Long): ZoneId = try {
        val resp = iamApi.get()
            .uri("/internal/users/{id}/preferences", userId)
            .retrieve()
            .body(PreferencesResponse::class.java)
        resp?.timezone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.of("UTC")
    } catch (e: RestClientResponseException) {
        log.debug { "iam-api preferences lookup ${e.statusCode} (userId=$userId) — UTC fallback" }
        ZoneId.of("UTC")
    } catch (e: Exception) {
        log.warn(e) { "iam-api preferences lookup failed (userId=$userId) — UTC fallback" }
        ZoneId.of("UTC")
    }

    private data class PreferencesResponse(val timezone: String?)

    private companion object {
        /**
         * follower 가 leader 결과를 기다리는 상한. RestClient read 타임아웃(4s)보다 약간 길게 잡아,
         * iam 이 정상이면 follower 가 leader 의 실제 결과를 받고(보통 수십~수백 ms), leader 가 멈춘
         * 최악의 경우에만 이 상한에서 끊고 UTC 로 폴백한다.
         */
        const val FOLLOWER_WAIT_MILLIS = 4_500L
    }
}
