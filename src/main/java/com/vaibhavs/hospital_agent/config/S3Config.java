package com.vaibhavs.hospital_agent.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.net.URI;

@Configuration
public class S3Config {

    @Value("${aws.s3.region}") private String region;
    @Value("${aws.s3.endpoint:}") private String endpoint;
    @Value("${aws.s3.accessKey:}") private String accessKey;
    @Value("${aws.s3.secretKey:}") private String secretKey;

    private AwsCredentialsProvider credentials() {
        return accessKey.isBlank()
                ? DefaultCredentialsProvider.create()     // real AWS: role, profile or env vars
                : StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey));
    }

    @Bean
    S3Client s3Client() {
        var b = S3Client.builder().region(Region.of(region)).credentialsProvider(credentials());
        if (!endpoint.isBlank()) b.endpointOverride(URI.create(endpoint)).forcePathStyle(true);
        return b.build();
    }

    @Bean
    S3Presigner s3Presigner() {
        var b = S3Presigner.builder().region(Region.of(region)).credentialsProvider(credentials());
        if (!endpoint.isBlank()) {
            b.endpointOverride(URI.create(endpoint))
                    .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build());
        }
        return b.build();
    }
}