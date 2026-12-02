package com.vaibhavs.hospital_agent.service;

import com.vaibhavs.hospital_agent.entity.Report;
import org.springframework.ai.document.Document;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;

@Component
public class ReportIndexer {

    private static final int MAX_CHUNKS = 200;       // keeps a synchronous request bounded

    private final VectorStore vectorStore;
    private final JdbcTemplate jdbc;
    private final TokenTextSplitter splitter = new TokenTextSplitter();

    public ReportIndexer(VectorStore vectorStore, JdbcTemplate jdbc) {
        this.vectorStore = vectorStore;
        this.jdbc = jdbc;
    }

    public int index(Report r, String text) {
        var meta = new HashMap<String, Object>();
        meta.put("kind", "report");
        meta.put("patientId", r.getPatientId());
        meta.put("reportId", r.getId());
        meta.put("reportType", r.getReportType());
        meta.put("reportDate", r.getReportDate().toString());

        String header = "Report type: " + r.getReportType() + ", date: " + r.getReportDate() + "\n";
        List<Document> pieces = splitter.apply(List.of(new Document(header + text, meta)));

        if (pieces.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "No searchable text in the file");
        }
        if (pieces.size() > MAX_CHUNKS) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Report is too long to index");
        }

        List<Document> chunks = new ArrayList<>();
        for (int i = 0; i < pieces.size(); i++) {
            var m = new HashMap<>(meta);
            m.put("chunkIndex", i);
            String id = UUID.nameUUIDFromBytes(("report-" + r.getId() + "-" + i)
                    .getBytes(StandardCharsets.UTF_8)).toString();      // same id on retry: no duplicates
            chunks.add(new Document(id, pieces.get(i).getText(), m));
        }

        vectorStore.add(chunks);

        Integer stored = jdbc.queryForObject(
                "SELECT count(*) FROM vector_store WHERE metadata->>'reportId' = ?",
                Integer.class, String.valueOf(r.getId()));
        if (stored == null || stored != chunks.size()) {
            throw new IllegalStateException("Stored " + stored + " chunks, expected " + chunks.size());
        }
        return chunks.size();
    }

    public void remove(Long reportId) {
        vectorStore.delete(new FilterExpressionBuilder().eq("reportId", reportId).build());
    }
}