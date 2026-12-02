# Hospital Agent

**Chat with patient records in plain English.** A Spring Boot app where staff ask questions like *"What was Priya's hemoglobin?"* and an AI agent finds the patient, searches inside their medical reports, and answers only from what the reports say.

> **Status: v1.0, feature complete.** Runs fully on your own machine (local AI model, local S3). It uses **fake data only**

<!-- Add a screenshot or GIF of the chat page here: ![Chat demo](docs/chat-demo.png) -->

```
You:    Is there a patient named Priya Patel?
Agent:  Yes: Priya Patel (id 3, born 1995-01-20).

You:    What was her hemoglobin?
Agent:  10.9 g/dL, flagged low (Blood Test, 2026-09-01).

You:    What was her cholesterol?
Agent:  I couldn't find cholesterol in this patient's reports.
```

The last answer matters most. An AI that says "not found" is safer than one that invents a number.

## What this project shows

| Skill | Where |
|---|---|
| AI agents with tool calling | Spring AI `ChatClient` with SQL tools and a report search tool |
| Retrieval-augmented generation (RAG) | Chunking, embeddings and pgvector search, scoped to one patient |
| Reducing hallucination | Exact data comes from SQL, "not found" is explicit, answers must cite their source report |
| Reliable multi-system writes | Upload, database and vector index are kept consistent, with cleanup on failure |
| Cloud storage | AWS S3 through the AWS SDK, tested locally with LocalStack |
| Local-first AI | Runs on Ollama, so there is no API cost and no data leaves the machine |
| Backend fundamentals | REST API, validation, JPA, layered design, Docker |

## Features

- Chat interface that finds patients and answers questions about their reports
- Handles ambiguity: two patients named "Rahul Sharma" gets a follow-up question, not a guess
- Upload a report once, and it is stored, saved and made searchable in a single request
- Patient and report CRUD API
- Chat memory in PostgreSQL, so follow-ups like "show his reports" work
- Switchable AI provider (Ollama here, Bedrock or Gemini by configuration)

## How it works

### Big picture

```mermaid
flowchart LR
    User["Staff user<br/>browser chat page"] --> App["Hospital Agent<br/>Spring Boot + Spring AI"]
    App <--> LLM["Chat model<br/>Ollama, runs locally"]
    App --> Embed["Embedding model<br/>Ollama, runs locally"]
    App --> S3[("S3 or LocalStack<br/>report files")]
    subgraph PG["PostgreSQL with pgvector"]
        T[("patients, reports,<br/>chat history")]
        V[("report chunks<br/>and embeddings")]
    end
    App --> T
    App --> V
```

The app answers two kinds of questions in two different ways:

| Question | Example | Answered by |
|---|---|---|
| Exact records | "Find Rahul", "list her reports", "his phone number" | **SQL tools**, because ids, dates and phone numbers must be exact |
| What is inside a report | "What was the hemoglobin?", "Does she have anemia?" | **Search tool (RAG)**, which finds passages by meaning |

### Asking a question

The AI model never touches the database. It asks the app to run a tool, and the app runs it.

```mermaid
sequenceDiagram
    participant U as Staff user
    participant A as Agent (Spring AI)
    participant L as LLM
    participant D as PostgreSQL
    participant V as pgvector
    U->>A: What was Priya's hemoglobin?
    A->>L: Question, tool list and chat history
    L-->>A: Call findPatients("Priya")
    A->>D: SQL query
    D-->>A: Exact rows (Priya Patel, id 3)
    A->>L: Tool result
    L-->>A: Call searchReportContent(3, "hemoglobin")
    A->>V: Similarity search, filtered to patient 3 only
    V-->>A: Matching report passages
    A->>L: Passages
    L-->>A: Short answer based on the passages
    A-->>U: 10.9 g/dL (low), Blood Test 2026-09-01
```

The patient filter is applied **in Java code**, not in the prompt, so the model cannot search another patient's reports.

### Uploading a report

One request does everything, and the response comes back only when the report is searchable.

```mermaid
sequenceDiagram
    participant C as Client
    participant A as Hospital Agent
    participant S as S3
    participant D as PostgreSQL
    participant E as Embedding model
    participant V as pgvector
    C->>A: POST report (file, type, date) for a patient
    A->>A: Validate patient, size and that the file is real text
    A->>S: Upload file under a server-generated key
    A->>D: Save report row (status PENDING)
    A->>S: Fetch the file back and compare its SHA-256
    A->>A: Split the text into chunks
    A->>E: Create an embedding for each chunk
    A->>V: Store chunks tagged with patient id and report id
    A->>D: Mark report INDEXED
    A-->>C: 201 Created
    Note over A,V: If any step fails, vectors, row and file are removed and the client gets 502
```

**Why it is built this way.** A database transaction cannot undo an S3 upload, so the code does the steps in order and cleans up in reverse if something fails. Nothing is left half-saved.

| Step that fails | What gets cleaned up |
|---|---|
| Validation | Nothing was touched yet |
| S3 upload | Nothing to clean |
| Saving the row | The uploaded file |
| Fetch or checksum | Row and file |
| Chunking or embedding | Vectors, row and file |

### The data

```mermaid
erDiagram
    PATIENTS ||--o{ REPORTS : has
    REPORTS ||--o{ VECTOR_STORE : "indexed as chunks"
    PATIENTS {
        bigint id PK
        string full_name
        date dob
        string gender
        string phone
    }
    REPORTS {
        bigint id PK
        bigint patient_id FK
        string report_type
        date report_date
        string s3_key
        string index_status
        int chunk_count
    }
    VECTOR_STORE {
        uuid id PK
        text content
        json metadata
        vector embedding
    }
```

Report files live in S3. The `reports` table stores only the file's key. `vector_store` and the chat history table are created automatically by Spring AI.

## Keeping answers honest

Small AI models can state made-up facts with total confidence. In an early test, this agent invented a "Lipid Panel" report that did not exist. These safeguards came out of that:

- **Exact facts never go through the model's wording.** Patient and report lists come straight from SQL.
- **Patient filter in code.** Search is limited to one patient by the application, not by a prompt.
- **Explicit "not found".** If no retrieved passage mentions the item asked about, the tool says so, and the model is told not to guess.
- **Prompt rules.** Answer only from retrieved text, name the source report, quote numbers exactly.
- **Short chat memory.** One wrong answer can't snowball into later ones.

These reduce mistakes but don't remove them. Always check important values against the source report.

## Tech stack

| Area | Technology |
|---|---|
| Backend | Java 21, Spring Boot 4 (Web MVC, Data JPA, Validation), Maven |
| AI | Spring AI 2.x |
| Models | Ollama: `gemma4:e2b` (chat), `nomic-embed-text` (embeddings, 768 dimensions) |
| Database | PostgreSQL 17 with the pgvector extension |
| Files | AWS S3 via AWS SDK for Java v2, LocalStack for local use |
| Tooling | Docker, plain HTML and JavaScript chat page |

## Run it locally

You need JDK 21+, Maven, Docker, [Ollama](https://ollama.com) and [LocalStack](https://www.localstack.cloud) (with port 4566 available).

**1. Start PostgreSQL with pgvector.** A normal Postgres image does not include it.

```bash
docker run --name hospital-pgvector -e POSTGRES_USER=admin_user -e POSTGRES_PASSWORD=password \
  -e POSTGRES_DB=hospital -p 5001:5432 -d pgvector/pgvector:pg17
```

Then create the `patients` and `reports` tables (SQL below) and add some fake rows.

**2. Download the models.** The chat model must support tool calling (check for `tools` in `ollama show <model>`).

```bash
ollama pull gemma4:e2b
ollama pull nomic-embed-text
```

**3. Create the S3 bucket in LocalStack.**

```bash
aws --endpoint-url=http://localhost:4566 s3 mb s3://patient-reports
```

LocalStack accepts any dummy credentials (for example `test` / `test`).

**4. Configure.** Copy `.env.example` to `.env`:

```
DB_URL=jdbc:postgresql://localhost:5001/hospital
DB_USERNAME=admin_user
DB_PASSWORD=password
```

The S3 settings live in `application.properties`:

| Setting | Local value |
|---|---|
| `app.s3.bucket` | `patient-reports` |
| `app.s3.region` | `us-east-1` |
| `app.s3.endpoint` | `http://localhost:4566` (remove for real AWS) |
| `app.s3.access-key` / `secret-key` | `test` / `test` (remove for real AWS and use an IAM role) |
| `spring.ai.vectorstore.pgvector.dimensions` | `768`, which must match the embedding model |

Never commit `.env`.

**5. Run.**

```bash
mvn spring-boot:run
```

Open `http://localhost:5555/` (the port is `server.port`).

```sql
CREATE TABLE patients (
  id          BIGSERIAL PRIMARY KEY,
  full_name   VARCHAR(150) NOT NULL,
  dob         DATE,
  gender      VARCHAR(10),
  phone       VARCHAR(20),
  created_at  TIMESTAMP NOT NULL DEFAULT now()
);
CREATE INDEX idx_patients_name ON patients (lower(full_name));

CREATE TABLE reports (
  id           BIGSERIAL PRIMARY KEY,
  patient_id   BIGINT NOT NULL REFERENCES patients(id) ON DELETE CASCADE,
  report_type  VARCHAR(80) NOT NULL,
  report_date  DATE NOT NULL,
  s3_key       VARCHAR(300) NOT NULL,
  index_status VARCHAR(12) NOT NULL DEFAULT 'PENDING',
  chunk_count  INT NOT NULL DEFAULT 0,
  created_at   TIMESTAMP NOT NULL DEFAULT now()
);
CREATE INDEX idx_reports_patient ON reports (patient_id);
```

## Try it

Upload a text report for a patient (PowerShell):

```powershell
curl.exe -X POST http://localhost:5555/api/patients/4/reports -F "reportType=Blood Test" -F "reportDate=2026-12-01" -F "file=@report.txt;type=text/plain"
```

A `201` response with `"indexStatus": "INDEXED"` and a chunk count means the file is stored and searchable. Then ask in the chat page:

| Ask | Expected |
|---|---|
| "Is there a patient named Rahul Sharma?" | Two matches, then asks which one |
| "The one born in 1990. What was his cholesterol?" | The value from his report |
| "What was Priya's hemoglobin?" | The value, flagged low or normal as the report says |
| "What was Priya's cholesterol?" | "Not found", because it isn't in her report |

Compare each answer with the source report.

## API

| Method | URL | What it does |
|---|---|---|
| POST | `/api/chat` | Send `{"message": "..."}`, get `{"reply": "..."}` |
| GET | `/api/patients?name=` | Search patients (all if no name) |
| POST, GET, PUT, DELETE | `/api/patients`, `/api/patients/{id}` | Patient CRUD |
| POST | `/api/patients/{id}/reports` | Upload a report (multipart: `reportType`, `reportDate`, `file`) |
| GET | `/api/patients/{id}/reports` | List a patient's reports |
| GET, PUT, DELETE | `/api/reports/{id}` | Read, update or delete a report |
| POST | `/api/admin/reindex` | Rebuild all report chunks (development only) |

## Project layout

```
controllers/   REST endpoints
service/       Business logic: patients, reports, chat, report indexing
tools/         What the agent can do: patient tools, report search
config/        Spring AI setup (system prompt, memory, tools) and S3 setup
storage/       File storage interface and S3 implementation
entity/        Database classes
repository/    Database access
dto/           Request and response shapes
```

## Limitations

- **Text files only (`.txt`, `.md`).** PDFs need a text extraction step and scanned documents need OCR.
- **Small local model.** It can still skip tools or misquote a value, and replies can take tens of seconds on a CPU-only machine.
- **Uploads wait for embedding.** The request returns only after the report is searchable, so large reports are capped.
- **Not medical advice.** The agent repeats what reports say. It never diagnoses.

## Glossary (for beginners)

| Term | Meaning |
|---|---|
| LLM | A large language model, a program that writes text. It knows nothing about your data and forgets between requests. |
| Tool calling | The LLM asks the app to run a small function, and the app runs it and returns the result. |
| Agent | An LLM that chooses which tool to use and what to do with the result. |
| Chunking | Cutting a long document into short passages that are easier to search. |
| Embedding | A list of numbers that captures a text's meaning, so similar texts get similar numbers. |
| Vector store | A database that finds the stored embeddings closest to a question. Here, pgvector. |
| RAG | Retrieve relevant passages first, then let the LLM answer from them, like an open-book exam. |
| Hallucination | A confident answer that is made up. |
| Presigned URL | A temporary download link for a private file. |


## License

Add a license of your choice (for example MIT).