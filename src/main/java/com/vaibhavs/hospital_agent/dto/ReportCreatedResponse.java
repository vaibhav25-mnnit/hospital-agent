package com.vaibhavs.hospital_agent.dto;

import com.vaibhavs.hospital_agent.entity.Report;

import java.time.LocalDate;

public record ReportCreatedResponse(Long id, Long patientId, String reportType, LocalDate reportDate,
                                    String s3Key, String indexStatus, int chunkCount) {
    public static ReportCreatedResponse from(Report r) {
        return new ReportCreatedResponse(r.getId(), r.getPatientId(), r.getReportType(),
                r.getReportDate(), r.getS3Key(), r.getIndexStatus(), r.getChunkCount());
    }
}