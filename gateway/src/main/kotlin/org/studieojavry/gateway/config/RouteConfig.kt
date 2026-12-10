package org.studieojavry.gateway.config

import org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.setPath
import org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.uri
import org.springframework.cloud.gateway.server.mvc.filter.CircuitBreakerFilterFunctions.circuitBreaker
import org.springframework.cloud.gateway.server.mvc.filter.RetryFilterFunctions.retry
import org.springframework.cloud.gateway.server.mvc.handler.GatewayRouterFunctions.route
import org.springframework.cloud.gateway.server.mvc.handler.HandlerFunctions.http
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpStatus
import org.springframework.web.servlet.function.RequestPredicates.path
import org.springframework.web.servlet.function.RouterFunction
import org.springframework.web.servlet.function.ServerResponse
import org.studieojavry.gateway.filter.RateLimiter
import org.studieojavry.gateway.filter.RateLimitFilters

/**
 * Spring Cloud Gateway Server MVC 라우트 정의.
 *
 * yml 의 `spring.cloud.gateway.mvc.routes` 가 Spring Cloud 2025.1.x (gateway-server-webmvc 5.0)
 * 에서 인식되지 않는 이슈가 있어, Kotlin Bean 으로 명시 정의 — 컴파일 검증 + IDE 자동완성.
 *
 * Bean 기반 라우트는 MVC HandlerMapping 에 자동 등록되므로 Spring Security 의
 * requestMatchers 패턴 매칭도 정상 동작한다.
 *
 * SCG Server MVC 5.x API:
 *  - HandlerFunctions.http() 는 noargs — 실제 URI 는 `before(uri("..."))` 필터로 주입
 *  - circuitBreaker(name, fallbackPath) / retry(n) 는 표준 OOTB 필터
 */
@Configuration
class RouteConfig(
    private val downstream: DownstreamProperties,
    private val rateLimiter: RateLimiter,
) {

    // ⚠️ Route Bean 순서가 매칭 우선순위. 더 구체적인 path를 먼저 정의해야 한다.
    //    예: `/api/v1/users/me/notification-settings` 는 `/api/v1/users/**` 보다 더 구체적이라
    //         notiApiRoute 가 iamApiRoute 위에 와야 함.

    @Bean
    fun notiApiRoute(): RouterFunction<ServerResponse> =
        route("noti-api")
            .route(
                path("/api/v1/users/me/notification-settings/**")
                    .or(path("/api/v1/users/me/notification-settings"))
                    .or(path("/api/v1/users/me/notifications/**"))
                    .or(path("/api/v1/users/me/notifications"))
                    .or(path("/api/v1/users/me/device-tokens/**"))
                    .or(path("/api/v1/users/me/device-tokens")),
                http()
            )
            .before(uri(downstream.notiApi))
            .filter(circuitBreaker("notiApiCB", "/__fallback/noti-api"))
            .filter(retry(2))
            .build()

    // insight-api 의 path 가 `/api/v1/users/**` (iam) 의 서브셋이므로 iamApiRoute 위에 두어야
    // /users/me/activity-grass 가 iam 으로 잘못 라우팅되지 않는다. notiApiRoute 와 같은 패턴.
    @Bean
    fun insightApiRoute(): RouterFunction<ServerResponse> =
        route("insight-api")
            .route(
                path("/api/v1/users/me/activity-grass/**")
                    .or(path("/api/v1/users/me/activity-grass"))
                    .or(path("/api/v1/users/*/activity-grass/**"))
                    .or(path("/api/v1/users/*/activity-grass"))
                    .or(path("/api/v1/users/me/kpis")),
                http()
            )
            .before(uri(downstream.insightApi))
            .filter(circuitBreaker("insightApiCB", "/__fallback/insight-api"))
            .filter(retry(2))
            .build()

    // core-api 도 `/api/v1/users/me/*` (홈 대시보드 위젯) 와 `/api/v1/users/{id}/recent-activities`
    // (공개 프로필) 를 갖는다. iam 의 `/api/v1/users/**` 서브셋이므로 noti/insight 처럼 iamApiRoute
    // 위에 carve-out. 이게 없으면 위젯 호출이 iam-api 로 잘못 라우팅되어 404 가 난다.
    // ⚠️ MeController / PublicProfileController 에 me-scoped endpoint 를 추가하면 여기도 같이 추가할 것.
    @Bean
    fun coreApiUserRoute(): RouterFunction<ServerResponse> =
        route("core-api-user")
            .route(
                path("/api/v1/users/me/recent-active-cases")
                    .or(path("/api/v1/users/me/recent-activities"))
                    .or(path("/api/v1/users/me/watchlist"))
                    .or(path("/api/v1/users/me/watchlist-feed"))
                    .or(path("/api/v1/users/me/following-feed"))
                    .or(path("/api/v1/users/me/suggested-followees"))
                    .or(path("/api/v1/users/*/recent-activities")),
                http()
            )
            .before(uri(downstream.coreApi))
            .filter(circuitBreaker("coreApiCB", "/__fallback/core-api"))
            .filter(retry(2))
            .build()

    /**
     * 게스트("로그인 없이 둘러보기") 토큰 발급 — 무인증 public. per-IP rate limit 로 계정 폭주/남용 방어.
     * iamApiRoute(`/api/v1/auth` 하위) 의 서브셋이라 더 구체적인 이 라우트를 위에 선언해야 먼저 매칭된다.
     * 비멱등 create 라 retry 미적용(재시도 시 중복 게스트 생성 방지).
     */
    @Bean
    fun guestLoginRoute(): RouterFunction<ServerResponse> =
        route("auth-guest")
            .route(path("/api/v1/auth/guest"), http())
            .before(uri(downstream.iamApi))
            .filter(RateLimitFilters.perIp(rateLimiter, "auth-guest", capacity = 5.0, refillPerSec = 0.05))
            .filter(circuitBreaker("iamApiCB", "/__fallback/iam-api"))
            .build()

    /**
     * 리뷰어("내 계정 둘러보기") 읽기 전용 토큰 발급 — 무인증 public. per-IP rate limit 로 남용(토큰 폭주) 방어.
     * iamApiRoute(`/api/v1/auth` 하위) 의 서브셋이라 더 구체적인 이 라우트를 위에 선언해야 먼저 매칭된다.
     * 비멱등 발급이라 retry 미적용.
     */
    @Bean
    fun reviewerLoginRoute(): RouterFunction<ServerResponse> =
        route("auth-reviewer")
            .route(path("/api/v1/auth/reviewer"), http())
            .before(uri(downstream.iamApi))
            .filter(RateLimitFilters.perIp(rateLimiter, "auth-reviewer", capacity = 10.0, refillPerSec = 0.1))
            .filter(circuitBreaker("iamApiCB", "/__fallback/iam-api"))
            .build()

    /**
     * agent 연결 토큰 관리(발급/조회/폐기) — 웹 세션 전용. api/v1/me 하위는 기존 어떤 라우트에도
     * 안 잡히므로 명시. iam-api 소속이며 기본 체인(JWT)으로 인증된다.
     */
    @Bean
    fun agentConnectionsRoute(): RouterFunction<ServerResponse> =
        route("agent-connections")
            .route(
                path("/api/v1/me/agent-connections/**")
                    .or(path("/api/v1/me/agent-connections")),
                http()
            )
            .before(uri(downstream.iamApi))
            .filter(circuitBreaker("iamApiCB", "/__fallback/iam-api"))
            .filter(retry(2))
            .build()

    /**
     * 프로젝트 바인딩 관리(생성/조회) + 기존 Case 사후 귀속(`/api/v1/me/cases/{id}/project-binding`) —
     * 웹 세션 전용, **core-api** 소속(cases/captures/project 가 core). api/v1/me 하위라 기존 라우트에 안
     * 잡히므로 명시. audience 는 HeaderInjectionFilter 에서 core-api 로 정합.
     */
    @Bean
    fun projectBindingsRoute(): RouterFunction<ServerResponse> =
        route("project-bindings")
            .route(
                path("/api/v1/me/project-bindings/**")
                    .or(path("/api/v1/me/project-bindings"))
                    .or(path("/api/v1/me/cases/*/project-binding")),
                http()
            )
            .before(uri(downstream.coreApi))
            .filter(circuitBreaker("coreApiCB", "/__fallback/core-api"))
            .filter(retry(2))
            .build()

    @Bean
    fun iamApiRoute(): RouterFunction<ServerResponse> =
        route("iam-api")
            .route(
                path("/api/v1/auth/**")
                    .or(path("/api/v1/users/**"))
                    .or(path("/api/v1/workspaces/**"))
                    .or(path("/api/v1/invitations/**"))
                    .or(path("/avatars/**")),
                http()
            )
            .before(uri(downstream.iamApi))
            .filter(circuitBreaker("iamApiCB", "/__fallback/iam-api"))
            .filter(retry(2))
            .build()

    // ── 공개(무인증) publish 경로 — per-IP rate limit 로 익명 DoS 방어 ──────────────────
    // ⚠️ 아래 두 공개 라우트는 publishApiRoute(관리 API) 위에 선언해야 한다. by-slug 는
    //    `/api/v1/publishments/**` 의 서브셋이라, 더 구체적인 이 라우트가 먼저 매칭돼야 함.
    //    관리 API(create/update/delete/list/me)는 인증(JWT) + per-user 라 rate limit 미적용.

    /**
     * 렌더 비용이 큰 공개 export — PDF(OpenHTMLToPdf 풀 렌더) / MD. 엄격 제한(버스트 5, 10초당 1회).
     * 1cpu 박스에서 익명이 PDF 를 연타하면 CPU 고갈 → 여기서 downstream 전에 429 로 차단.
     */
    @Bean
    fun publishPublicExportRoute(): RouterFunction<ServerResponse> =
        route("publish-public-export")
            .route(
                path("/p/*.pdf")
                    .or(path("/api/v1/publishments/by-slug/*/export.pdf"))
                    .or(path("/api/v1/publishments/by-slug/*/export.md")),
                http()
            )
            .before(uri(downstream.publishApi))
            .filter(RateLimitFilters.perIp(rateLimiter, "publish-export", capacity = 5.0, refillPerSec = 0.1))
            .filter(circuitBreaker("publishApiCB", "/__fallback/publish-api"))
            .filter(retry(2))
            .build()

    /**
     * 공개 페이지(HTML) + 첨부 파일. 넉넉한 제한(버스트 120, 초당 10)으로
     * 정상 열람(한 페이지가 이미지 다수 요청)은 통과, 대량 스크래핑/봇만 억제.
     *
     * 참고: 예전엔 여기 by-slug 하위 전체도 포함해 공개 JSON 조회를 rate-limit 했으나, 그 GET 엔드포인트가
     *       제거됨(2026-07-31). 남은 공개 by-slug 는 export.pdf, export.md 뿐이고 그건 위 export 라우트가
     *       담당. 관리용 by-slug(PATCH, POST, DELETE)는 아래 publishApiRoute(인증)로 폴백된다.
     */
    @Bean
    fun publishPublicRoute(): RouterFunction<ServerResponse> =
        route("publish-public")
            .route(
                path("/p/**"),
                http()
            )
            .before(uri(downstream.publishApi))
            .filter(RateLimitFilters.perIp(rateLimiter, "publish-public", capacity = 120.0, refillPerSec = 10.0))
            .filter(circuitBreaker("publishApiCB", "/__fallback/publish-api"))
            .filter(retry(2))
            .build()

    // 공개 Explore 목록(GET /api/v1/publishments/public) — 무인증(로그아웃도 접근: 랜딩/SEO/데모).
    // 관리 라우트(publishApiRoute)가 잡는 publishments 와일드카드의 서브셋이라, 그보다 먼저 선언해야 매칭됨.
    // 익명 접근이므로 per-IP rate limit 로 스크래핑/DoS 억제(슬림 카드라 넉넉히: 버스트 60, 초당 5).
    @Bean
    fun publishPublicListRoute(): RouterFunction<ServerResponse> =
        route("publish-public-list")
            .GET("/api/v1/publishments/public", http())
            .before(uri(downstream.publishApi))
            .filter(RateLimitFilters.perIp(rateLimiter, "publish-public-list", capacity = 60.0, refillPerSec = 5.0))
            .filter(circuitBreaker("publishApiCB", "/__fallback/publish-api"))
            .filter(retry(2))
            .build()

    @Bean
    fun publishApiRoute(): RouterFunction<ServerResponse> =
        route("publish-api")
            .route(
                path("/api/v1/publishments/**")
                    .or(path("/api/v1/publishments")),
                http()
            )
            .before(uri(downstream.publishApi))
            .filter(circuitBreaker("publishApiCB", "/__fallback/publish-api"))
            .filter(retry(2))
            .build()

    @Bean
    fun publishDocsRoute(): RouterFunction<ServerResponse> =
        route("publish-docs")
            .GET("/api-docs/publish-api", http())
            .before(uri(downstream.publishApi))
            .before(setPath("/v3/api-docs"))
            .build()

    @Bean
    fun insightDocsRoute(): RouterFunction<ServerResponse> =
        route("insight-docs")
            .GET("/api-docs/insight-api", http())
            .before(uri(downstream.insightApi))
            .before(setPath("/v3/api-docs"))
            .build()

    /**
     * GitHub 웹훅 — GitHub 서버가 호출(앱 JWT 없음, 인증은 core-api 의 HMAC 서명 검증). 무인증 공개라 per-IP rate limit.
     * 비멱등처럼 보이지만 core-api 가 delivery id 로 멱등 처리하므로 재시도 안전 — 그래도 본문 재전송 비용을 피하려 retry 미적용.
     * coreApiRoute 보다 먼저 선언(그쪽 integrations 와일드카드의 서브셋).
     */
    @Bean
    fun githubWebhookRoute(): RouterFunction<ServerResponse> =
        route("github-webhook")
            .POST("/api/v1/integrations/github/webhook", http())
            .before(uri(downstream.coreApi))
            .filter(RateLimitFilters.perIp(rateLimiter, "github-webhook", capacity = 60.0, refillPerSec = 5.0))
            .filter(circuitBreaker("coreApiCB", "/__fallback/core-api"))
            .build()

    /**
     * agent 전용 기록 경로 — 로컬 커넥터(MCP)가 opaque 토큰으로 호출. core-api 가 서버.
     * 인증은 AgentSecurityConfig 의 전용 체인이 담당(HS256 JWT 아님). 비멱등 create 가 많고
     * 모든 쓰기가 Idempotency-Key 로 보호되므로 retry 는 붙이지 않는다(중복 전송 최소화).
     * 경로는 api/v1/agent 하위 전체.
     */
    @Bean
    fun agentApiRoute(): RouterFunction<ServerResponse> =
        route("agent-api")
            .route(
                path("/api/v1/agent/**"),
                http()
            )
            // 게이트웨이 코스 크기 캡 — 앱의 파일당 10 MiB 한도와 일관된 방어선(multipart 여유 포함 12 MiB).
            // Content-Length 가 있고 초과하면 큰 바디를 core 로 흘리기 전에 413 으로 거른다.
            .filter { request, next ->
                val declared = request.headers().firstHeader("Content-Length")?.toLongOrNull()
                if (declared != null && declared > MAX_AGENT_BODY_BYTES) {
                    ServerResponse.status(HttpStatus.PAYLOAD_TOO_LARGE).build()
                } else {
                    next.handle(request)
                }
            }
            .before(uri(downstream.coreApi))
            .filter(circuitBreaker("coreApiCB", "/__fallback/core-api"))
            .build()

    /**
     * Sentry 웹훅 — Sentry 서버가 호출(앱 토큰 없음, 인증은 core-api 의 Sentry-Hook-Signature HMAC 검증). 무인증 공개라 per-IP rate limit.
     * core-api 가 본문 sha256 으로 멱등 처리하므로 재시도 안전 — 본문 재전송 비용을 피하려 retry 미적용.
     * coreApiRoute 보다 먼저 선언(그쪽 integrations 와일드카드의 서브셋).
     */
    @Bean
    fun sentryWebhookRoute(): RouterFunction<ServerResponse> =
        route("sentry-webhook")
            .POST("/api/v1/integrations/sentry/webhook", http())
            .before(uri(downstream.coreApi))
            .filter(RateLimitFilters.perIp(rateLimiter, clientIp, "sentry-webhook", capacity = 60.0, refillPerSec = 5.0))
            .filter(circuitBreaker("coreApiCB", "/__fallback/core-api"))
            .build()

    @Bean
    fun coreApiRoute(): RouterFunction<ServerResponse> =
        route("core-api")
            .route(
                path("/api/v1/error-cases/**")
                    .or(path("/api/v1/error-attachments/**"))
                    .or(path("/api/v1/error-snippets/**"))
                    .or(path("/api/v1/step-attempt-types/**"))
                    // 게스트 데모 — 사용 가이드 대상 조회(GET /api/v1/demo/guide)
                    .or(path("/api/v1/demo/**"))
                    // GitHub 연동(설치 연결·목록). 웹훅은 위 githubWebhookRoute 가 먼저 잡는다.
                    .or(path("/api/v1/integrations/**"))
                    // 자동 수집 초안의 사용자 검토·반영(import)·폐기 — 웹 세션 사용자 전용(core-api).
                    //  큐(bare)와 하위 모두. HeaderInjectionFilter 의 aud=core-api 매핑과 반드시 정합.
                    .or(path("/api/v1/captures"))
                    .or(path("/api/v1/captures/**")),
                http()
            )
            .before(uri(downstream.coreApi))
            .filter(circuitBreaker("coreApiCB", "/__fallback/core-api"))
            .filter(retry(2))
            .build()

    /**
     * Swagger UI aggregator 용 다운스트림 docs 프록시.
     * `/api-docs/iam-api` → iam-api:8080/v3/api-docs, `/api-docs/core-api` → core-api:8081/v3/api-docs.
     * 게이트웨이와 same-origin 으로 노출되어 swagger-ui 가 CORS 없이 스펙을 fetch.
     */
    @Bean
    fun iamDocsRoute(): RouterFunction<ServerResponse> =
        route("iam-docs")
            .GET("/api-docs/iam-api", http())
            .before(uri(downstream.iamApi))
            .before(setPath("/v3/api-docs"))
            .build()

    @Bean
    fun notiDocsRoute(): RouterFunction<ServerResponse> =
        route("noti-docs")
            .GET("/api-docs/noti-api", http())
            .before(uri(downstream.notiApi))
            .before(setPath("/v3/api-docs"))
            .build()

    @Bean
    fun coreDocsRoute(): RouterFunction<ServerResponse> =
        route("core-docs")
            .GET("/api-docs/core-api", http())
            .before(uri(downstream.coreApi))
            .before(setPath("/v3/api-docs"))
            .build()

    /**
     * `agent` 그룹 docs — core-api 의 `/v3/api-docs/agent`(GroupedOpenApi, 에이전트 경로만).
     * 커넥터(TS) 계약 타입 생성(openapi-typescript)의 소스. `/api-docs` 하위는 permitAll.
     */
    @Bean
    fun agentDocsRoute(): RouterFunction<ServerResponse> =
        route("agent-docs")
            .GET("/api-docs/agent", http())
            .before(uri(downstream.coreApi))
            .before(setPath("/v3/api-docs/agent"))
            .build()
}

/** 에이전트 경로 게이트웨이 바디 상한 — 앱 파일당 10 MiB + multipart 여유. */
private const val MAX_AGENT_BODY_BYTES = 12L * 1024 * 1024
