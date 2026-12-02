package com.vaibhavs.hospital_agent.service;

import com.vaibhavs.hospital_agent.dto.ReportRequest;
import com.vaibhavs.hospital_agent.entity.Report;
import com.vaibhavs.hospital_agent.repository.PatientRepository;
import com.vaibhavs.hospital_agent.repository.ReportRepository;
import com.vaibhavs.hospital_agent.storage.ReportFileStore;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.core.exception.SdkException;

import java.io.IOException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
@Service
public class ReportService {

    private static final Logger log = LoggerFactory.getLogger(ReportService.class);
    private static final long MAX_BYTES = 2_000_000;

    private final ReportRepository reports;
    private final PatientRepository patients;
    private final ReportFileStore store;
    private final ReportIndexer indexer;
    private final TransactionTemplate tx;

    public ReportService(ReportRepository reports, PatientRepository patients,
                         ReportFileStore store, ReportIndexer indexer,
                         PlatformTransactionManager txManager) {
        this.reports = reports;
        this.patients = patients;
        this.store = store;
        this.indexer = indexer;
        this.tx = new TransactionTemplate(txManager);
    }
    public List<Report> listForPatient(Long patientId) {
        requirePatient(patientId);
        return reports.findByPatientId(patientId);
    }

    public Report get(Long id) {
        return reports.findById(id).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Report " + id + " not found"));
    }

//    @Transactional
//    public Report create(Long patientId, ReportRequest req) {
//        requirePatient(patientId);
//        Report r = new Report();
//        r.setPatientId(patientId);
//        apply(r, req);
//        return reports.save(r);
//    }

    public Report create(Long patientId, String reportType, LocalDate reportDate, MultipartFile file) {
        // 1. validate everything before any remote call
        requirePatient(patientId);
        if (reportType == null || reportType.isBlank() || reportDate == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "reportType and reportDate are required");
        }
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "file is required");
        }
        if (file.getSize() > MAX_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "File exceeds 2 MB");
        }
        String name = String.valueOf(file.getOriginalFilename()).toLowerCase();
        if (!(name.endsWith(".txt") || name.endsWith(".md"))) {
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Only .txt and .md files are supported");
        }
        byte[] original = readBytes(file);
        decodeText(original);                                   // rejects binary files before upload
        String sha = sha256(original);

        // 2. upload to S3 (the key is generated here, never taken from the client)
        String key = "reports/" + patientId + "/" + UUID.randomUUID() + ".txt";
        storage("upload", () -> { store.put(key, original, "text/plain; charset=utf-8"); return null; });

        Long reportId = null;
        try {
            // 3. save the row (short transaction)
            reportId = tx.execute(s -> {
                Report r = new Report();
                r.setPatientId(patientId);
                r.setReportType(reportType.trim());
                r.setReportDate(reportDate);
                r.setS3Key(key);
                r.setIndexStatus("PENDING");
                return reports.save(r).getId();
            });

            // 4. fetch back from S3 and verify it is the same file
            byte[] stored = storage("fetch", () -> store.get(key));
            if (!sha.equals(sha256(stored))) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Stored file differs from the uploaded file");
            }

            // 5. chunk, embed, store vectors, verify the count
            Report saved = reports.findById(reportId).orElseThrow();
            int chunks = indexer.index(saved, decodeText(stored));

            // 6. mark done (short transaction)
            Long id = reportId;
            return tx.execute(s -> {
                Report r = reports.findById(id).orElseThrow();
                r.setIndexStatus("INDEXED");
                r.setChunkCount(chunks);
                return reports.save(r);
            });

        } catch (RuntimeException e) {
            compensate(reportId, key);
            if (e instanceof ResponseStatusException rse) throw rse;
            log.error("Report pipeline failed for patient {}: {}", patientId, e.toString());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Report could not be processed. Nothing was saved.");
        }
    }

    // undo in reverse order: vectors, then row, then file
    private void compensate(Long reportId, String key) {
        if (reportId != null) {
            attempt("remove vectors of report " + reportId, () -> indexer.remove(reportId));
            attempt("delete row " + reportId, () -> tx.executeWithoutResult(s -> reports.deleteById(reportId)));
        }
        attempt("delete file " + key, () -> store.delete(key));
    }

    private void attempt(String what, Runnable action) {
        try { action.run(); }
        catch (Exception e) { log.error("CLEANUP FAILED ({}): {}. Manual cleanup needed.", what, e.getMessage()); }
    }

    private <T> T storage(String step, Supplier<T> action) {
        try { return action.get(); }
        catch (SdkException e) {                                 // S3 errors and connection failures
            log.error("Storage {} failed: {}", step, e.getMessage());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "File storage unavailable (" + step + ")");
        }
    }

    private static byte[] readBytes(MultipartFile file) {
        try { return file.getBytes(); }
        catch (IOException e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Could not read the file"); }
    }

    private static String decodeText(byte[] bytes) {
        try {
            String t = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
            if (t.isBlank() || t.indexOf('\0') >= 0) throw new CharacterCodingException();
            return t;
        } catch (CharacterCodingException e) {
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "File must be readable UTF-8 text");
        }
    }

    private static String sha256(byte[] data) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data)); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    @Transactional
    public Report update(Long id, ReportRequest req) {
        Report r = get(id);
        apply(r, req);
        return reports.save(r);
    }

    @Transactional
    public void delete(Long id) {
        reports.delete(get(id));
    }

    private void requirePatient(Long patientId) {
        if (!patients.existsById(patientId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Patient " + patientId + " not found");
        }
    }

    private void apply(Report r, ReportRequest req) {
        r.setReportType(req.reportType().trim());
        r.setReportDate(req.reportDate());
        r.setS3Key(req.s3Key().trim());
    }
}