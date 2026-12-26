package com.slz.crm.platform.health;

import io.minio.BucketExistsArgs;
import io.minio.MinioClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.actuate.health.Status;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Component;

/** MinIO 存储健康指示器：仅在装配 {@link MinioClient} 时启用，DOWN 状态附带 endpoint/bucket/error 明细。 */
@Component("minioHealthIndicator")
@ConditionalOnBean(MinioClient.class)
public class MinioHealthIndicator implements HealthIndicator {

  private final MinioClient minioClient;
  private final String endpoint;
  private final String bucket;

  public MinioHealthIndicator(
      MinioClient minioClient,
      @Value("${knowledge.minio.endpoint:http://localhost:9000}") String endpoint,
      @Value("${knowledge.minio.bucket:knowledge-files}") String bucket) {
    this.minioClient = minioClient;
    this.endpoint = endpoint;
    this.bucket = bucket;
  }

  @Override
  @SuppressWarnings("PMD.AvoidCatchingGenericException") // 健康检查边界：MinIO外呼失败按DOWN呈现不抛
  public Health health() {
    Health result;
    try {
      boolean exists = minioClient.bucketExists(BucketExistsArgs.builder().bucket(bucket).build());
      if (exists) {
        result = up().build();
      } else {
        result = down().withDetail("message", "MinIO 可达但存储桶不存在").build();
      }
    } catch (Exception exception) {
      result = down().withDetail("error", describe(exception)).build();
    }
    return result;
  }

  private Health.Builder up() {
    return Health.up().withDetail("endpoint", endpoint).withDetail("bucket", bucket);
  }

  private Health.Builder down() {
    return Health.status(Status.DOWN).withDetail("endpoint", endpoint).withDetail("bucket", bucket);
  }

  private static String describe(Exception exception) {
    return exception.getClass().getName() + ": " + exception.getMessage();
  }
}
