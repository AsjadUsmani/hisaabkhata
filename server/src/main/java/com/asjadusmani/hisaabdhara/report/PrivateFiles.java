package com.asjadusmani.hisaabdhara.report;

import java.net.URI;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

interface PrivateFiles {
  void put(UUID tenant, UUID id, String encrypted);

  String read(UUID tenant, UUID id);

  void delete(UUID tenant, UUID id);
}

@Configuration
class StorageConfiguration {
  @Bean
  PrivateFiles files(
      JdbcClient db,
      @Value("${hd.sandbox}") boolean sandbox,
      @Value("${HD_BUCKET:}") String bucket,
      @Value("${HD_S3_ENDPOINT:}") String endpoint,
      @Value("${HD_S3_REGION:ap-south-1}") String region) {
    if (sandbox) return new DatabaseSandbox(db);
    if (bucket.isBlank()) throw new IllegalStateException("Private export bucket required");
    var builder =
        S3Client.builder()
            .region(Region.of(region))
            .overrideConfiguration(b -> b.apiCallTimeout(Duration.ofSeconds(30)));
    if (!endpoint.isBlank()) {
      var uri = URI.create(endpoint);
      if (!"https".equals(uri.getScheme()))
        throw new IllegalStateException("HTTPS storage endpoint required");
      builder.endpointOverride(uri).forcePathStyle(true);
    }
    return new S3Files(builder.build(), bucket);
  }
}

record DatabaseSandbox(JdbcClient db) implements PrivateFiles {
  public void put(UUID t, UUID id, String value) {
    db.sql(
            "insert into export_sandbox(business_id,job_id,content) values(?,?,?) on"
                + " conflict(business_id,job_id) do update set content=excluded.content")
        .params(t, id, value)
        .update();
  }

  public String read(UUID t, UUID id) {
    return db.sql("select content from export_sandbox where business_id=? and job_id=?")
        .params(t, id)
        .query(String.class)
        .single();
  }

  public void delete(UUID t, UUID id) {
    db.sql("delete from export_sandbox where business_id=? and job_id=?").params(t, id).update();
  }
}

record S3Files(S3Client s3, String bucket) implements PrivateFiles, AutoCloseable {
  private static String path(UUID t, UUID id) {
    return "private/" + t + "/reports/" + id;
  }

  public void put(UUID t, UUID id, String value) {
    s3.putObject(
        b -> b.bucket(bucket).key(path(t, id)).contentType("application/octet-stream"),
        RequestBody.fromString(value));
  }

  public String read(UUID t, UUID id) {
    return s3.getObjectAsBytes(b -> b.bucket(bucket).key(path(t, id))).asUtf8String();
  }

  public void delete(UUID t, UUID id) {
    s3.deleteObject(b -> b.bucket(bucket).key(path(t, id)));
  }

  public void close() {
    s3.close();
  }
}
