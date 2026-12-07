package org.studieojavry.iamapi.reviewer.config

import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Configuration

/**
 * 리뷰어 읽기 전용 세션 설정 등록. iam-api 는 `@ConfigurationPropertiesScan` 이 없어 명시 등록이 필요하다.
 */
@Configuration
@EnableConfigurationProperties(ReviewerProperties::class)
class ReviewerConfig
