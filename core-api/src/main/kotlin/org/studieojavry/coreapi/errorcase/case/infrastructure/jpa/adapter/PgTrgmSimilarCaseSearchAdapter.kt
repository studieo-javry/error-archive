package org.studieojavry.coreapi.errorcase.case.infrastructure.jpa.adapter

import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import org.studieojavry.coreapi.errorcase.case.application.port.SimilarCaseHit
import org.studieojavry.coreapi.errorcase.case.application.port.SimilarCaseSearchPort

/**
 * [SimilarCaseSearchPort] 의 Postgres `pg_trgm` 구현.
 *
 * `word_similarity(q, title)` — 입력한 짧은 제목 q 가 기존 title 안의 어느 구절과 가장 닮았는지(0~1).
 * 짧은/부분 입력(타이핑 중)에 적합해 `similarity()` 보다 이 함수를 쓴다.
 * 스코프 파라미터가 null 이면 그 조건을 건너뛴다(NULL 비교는 bigint 캐스팅으로 파라미터 타입 명시).
 *
 * ### 왜 `word_similarity(q,title) >= minScore` 가 아니라 `q <% title` 인가 (인덱스 가용성)
 * 함수 형태의 필터 `word_similarity(:q, title) >= :minScore` 는 **GIN(gin_trgm_ops) 인덱스를 쓸 수 없어**
 * 매 행 word_similarity 를 계산하는 Seq Scan 으로만 실행된다(실측: 코퍼스 10만·다양한 제목에서 p50 ~990ms).
 * `pg_trgm` 의 `<%` 연산자는 `word_similarity_threshold` GUC 를 기준으로 동작하고 **GIN 인덱스를 탈 수 있다**
 * (같은 조건에서 Bitmap Index Scan, p50 ~3ms). `q <% title` ≡ `word_similarity(q,title) >= word_similarity_threshold`
 * 이므로, 요청마다 `set_config('pg_trgm.word_similarity_threshold', minScore, local=true)` 로 임계를 minScore 에
 * 맞추면 **결과 의미는 이전과 동일**(id 집합 일치 검증 완료)하면서 실행계획만 인덱스 사용으로 바뀐다.
 * 실제 채택 여부는 선택도·규모에 따라 플래너가 결정하지만, 함수 형태는 **애초에 인덱스 자체가 불가능**하다.
 * `set_config(..., is_local=true)` 는 트랜잭션 스코프라 [Transactional] 필요.
 */
@Repository
class PgTrgmSimilarCaseSearchAdapter(
    @PersistenceContext private val em: EntityManager,
) : SimilarCaseSearchPort {

    @Transactional(readOnly = true)
    override fun search(
        q: String,
        workspaceId: Long?,
        ownerUserId: Long?,
        minScore: Double,
        limit: Int,
    ): List<SimilarCaseHit> {
        // 이 트랜잭션 한정으로 word_similarity 임계 = minScore (아래 `<%` 가 이 값을 기준으로 GIN 을 탄다)
        em.createNativeQuery("SELECT set_config('pg_trgm.word_similarity_threshold', :thr, true)")
            .setParameter("thr", minScore.coerceIn(0.0, 1.0).toString())
            .singleResult

        val sql = """
            SELECT id, word_similarity(:q, title) AS score
            FROM error_case
            WHERE (CAST(:workspaceId AS bigint) IS NULL OR meta_workspace_id = CAST(:workspaceId AS bigint))
              AND (CAST(:ownerUserId AS bigint) IS NULL OR owner_user_id = CAST(:ownerUserId AS bigint))
              AND :q <% title
            ORDER BY score DESC, id DESC
            LIMIT :limit
        """.trimIndent()

        @Suppress("UNCHECKED_CAST")
        val rows = em.createNativeQuery(sql)
            .setParameter("q", q)
            .setParameter("workspaceId", workspaceId)
            .setParameter("ownerUserId", ownerUserId)
            .setParameter("limit", limit)
            .resultList as List<Array<Any?>>

        return rows.map { r ->
            SimilarCaseHit(
                caseId = (r[0] as Number).toLong(),
                score = (r[1] as Number).toDouble(),
            )
        }
    }
}
