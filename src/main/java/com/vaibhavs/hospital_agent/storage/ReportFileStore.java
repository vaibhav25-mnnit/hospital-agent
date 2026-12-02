package com.vaibhavs.hospital_agent.storage;

import java.time.Duration;

public interface ReportFileStore {
    void put(String key, byte[] bytes, String contentType);
    byte[] get(String key);
    void delete(String key);
    String presignedUrl(String key, Duration validFor);
}