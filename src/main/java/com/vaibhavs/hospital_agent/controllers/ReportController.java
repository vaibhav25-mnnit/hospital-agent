package com.vaibhavs.hospital_agent.controllers;

import com.vaibhavs.hospital_agent.dto.ReportCreatedResponse;
import com.vaibhavs.hospital_agent.dto.ReportRequest;
import com.vaibhavs.hospital_agent.dto.ReportResponse;
import com.vaibhavs.hospital_agent.service.*;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api")
public class ReportController {

    private final ReportService service;

    public ReportController(ReportService service) {
        this.service = service;
    }

    @GetMapping("/patients/{patientId}/reports")
    public List<ReportResponse> listForPatient(@PathVariable Long patientId) {
        return service.listForPatient(patientId).stream().map(ReportResponse::from).toList();
    }

    @PostMapping(value = "/patients/{patientId}/reports", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public ReportCreatedResponse create(@PathVariable Long patientId,
                                        @RequestParam String reportType,
                                        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate reportDate,
                                        @RequestParam("file") MultipartFile file) {
        return ReportCreatedResponse.from(service.create(patientId, reportType, reportDate, file));
    }

    @GetMapping("/reports/{id}")
    public ReportResponse get(@PathVariable Long id) {
        return ReportResponse.from(service.get(id));
    }

    @PutMapping("/reports/{id}")
    public ReportResponse update(@PathVariable Long id, @Valid @RequestBody ReportRequest req) {
        return ReportResponse.from(service.update(id, req));
    }

    @DeleteMapping("/reports/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        service.delete(id);
    }
}