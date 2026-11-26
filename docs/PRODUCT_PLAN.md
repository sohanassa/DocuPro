# DocuPro: Product and Technical Plan

## 1. Purpose

DocuPro is a local-first, web-based document assistant. A human user adds
documents to one knowledge base, asks questions grounded in those documents,
and requests new documents or drafts based on them. The initial release runs on
one user's MacBook and uses Bionic's OpenAI-compatible API for local inference.
The design leaves room for additional model providers later.

This document defines the initial product scope, user experience, architecture,
data flows, technology choices, and delivery plan. It is a blueprint for
implementation, not a claim that the application already exists.

## 2. Goals and non-goals

### Initial goals

- Upload PDF (including scanned PDF), DOCX, TXT, Markdown, and HTML files into
  one knowledge base.
- Extract and index their contents at upload time, with visible ingestion
  progress and a clear completion or failure state.
- Ask questions, search, summarize, and draft documents using the single
  knowledge base as context.
- Run the web UI, API, knowledge base, MCP server, Python document worker, and
  the local model endpoint locally.
- Keep document processing and model inference on the user's machine.
- Provide editable, documented knowledge-base settings with safe validation.
- Keep model-provider and deployment boundaries replaceable for future growth.

### Not in the initial release

- A cloud-hosted multi-user service, remote authentication, or team sharing.
- Sending documents to hosted model providers.
- Autonomous actions such as emailing, publishing, or modifying source files.
- Support for formats beyond the explicitly listed initial formats or
  handwriting recognition.

## 3. Users, documents, and the knowledge base

The users described in this plan are **human users** of the web application,
not AI agents. The knowledge worker, researcher, author, and local-first user
below are human usage profiles, not separate accounts or software agents.
DocuPro's chatbot uses an AI model, and the MCP server exposes tools to the
application's orchestration service; those are system components, not the
people meant by "users."

The initial product has **one knowledge base** for the local DocuPro
installation. It is the container/library that holds all uploaded documents
and their searchable text, chunks, and metadata (with embeddings planned for
semantic-search support). A document is one file inside that knowledge base;
the terms are not interchangeable. The user
does not create, choose, or switch between multiple knowledge bases in the
initial release. A knowledge-base record may still exist internally to hold
global settings and provide a clean path to optional multi-collection support
later, but multiple knowledge bases are not an MVP feature.

- **Knowledge worker:** uploads reference material and gets sourced answers.
- **Researcher:** searches across the single library, compares sources, and
  summarizes.
- **Author:** generates a first draft based on the library and exports it.
- **Local-first user:** keeps files and model requests on their own computer
  and adjusts retrieval settings without editing source code.

## 4. Product experience

### Visual direction

- Minimal, modern interface with a charcoal/black foundation, layered greys,
  and restrained neon-green highlights for primary actions and status.
- High-contrast readable text, visible keyboard focus, and status indicators
  that do not rely on color alone.
- Desktop-first responsive layout, usable on smaller screens.
- Keep animation subtle; respect reduced-motion preferences.

### Main layout

- **Left navigation:** DocuPro identity, the single Knowledge Base library,
  settings, and service status.
- **Center workspace:** conversation, search results, or document preview.
- **Context panel (collapsible):** cited source passages and document details.
- **Composer:** question/instruction, mode selector, attachment/context
  indicator, and send action.

### Core screens

1. **Home / Chat:** ask a question against the single knowledge base, switch
   between answer, search, and draft tasks, and inspect citations.
2. **Knowledge base:** browse documents, upload files, check ingestion jobs,
   retry failures, and remove documents.
3. **Knowledge-base settings:** inspect and edit supported retrieval and
   ingestion settings; show validation, warnings, and effective values.
4. **Application settings:** check model API/MCP/database health, choose an
   installed model, and inspect local service addresses.

### Interaction principles

- Make it clear that requests use the single knowledge base and show the
  selected model before a request.
- Clearly distinguish grounded answers, generated drafts, and unsupported
  answers. Show source citations when retrieval returns sources.
- Never display an upload as ready until indexing has completed.
- Show actionable errors for unsupported files, service outages, and failed
  ingestion; retain enough job state to retry.
- Let the user inspect source passages rather than treating model output as
  authoritative.

## 5. Main user flows

### First run

1. The human user starts Bionic's OpenAI-compatible local model endpoint and
   makes the Qwen 3.5 9B chat model available.
2. User starts DocuPro's local services using the documented run command.
3. A setup/status screen checks API, MCP, database, and model
   availability.
4. DocuPro initializes its single knowledge base automatically.
5. The app explains that documents and inference stay local in this
   configuration.

The app should report missing dependencies with explicit setup instructions;
it must not silently switch to a remote provider.

### Upload and ingestion

1. The user uploads one or more files into the single knowledge base.
2. The API validates file count, file size (50 MB per file and 200 MB per
   batch initially), extension, and content type; stores the original in local
   managed storage and creates a document/job record.
3. The ingestion pipeline uses the local Python worker for extraction and
   cleanup (including OCR for scanned PDFs), normalizes content, chunks it,
   and stores extracted text and citation metadata in the local database. The
   MVP uses lexical retrieval and does not require an embedding model.
4. The UI polls or subscribes to job status and displays queued, processing,
   complete, or failed states. It shows a concise error and retry action when
   appropriate.
5. On completion, the document becomes searchable and the UI confirms that it
   is ready.

The pipeline should be idempotent per document version: retries must not leave
duplicate chunks. Replacing a file creates a new version and only marks it
ready when its new index is committed.

### Ask / search

1. The user submits a question against the single knowledge base.
2. The orchestration service retrieves relevant chunks from the knowledge-base
   service. The same service powers the MCP tools available to external MCP
   clients.
3. It builds a bounded prompt from the question and retrieved passages and
   calls the configured chat model through Spring AI.
4. It returns the response, citations (document name and page/section where
   available), and any useful follow-up suggestions.
5. If retrieval produces no relevant evidence, the response says so and
   avoids presenting an unsupported answer as sourced fact.

### Create a document

1. User chooses a draft type or gives an instruction and optionally selects
   source documents.
2. The app retrieves relevant passages, asks the model for a draft, and
   returns editable content with citations/source notes.
3. The user reviews and copies or downloads the result as PDF, DOCX, TXT,
   Markdown, or HTML.

Generated files are separate from source uploads and are never silently saved
over an existing document.

### Change knowledge-base settings

1. The user opens settings for the single knowledge base.
2. The UI presents the supported retrieval count and minimum keyword overlap.
3. Changes are validated and take effect immediately without re-ingestion.
   Chunk-size and embedding settings are deferred.

## 6. Proposed architecture

```mermaid
flowchart LR
  Browser[Static HTML CSS JavaScript UI]
  API[Spring Boot API and orchestration]
  MCP[MCP JSON-RPC endpoint in API]
  H2[(Embedded H2 local database)]
  Files[(Local original files)]
  ModelAPI[OpenAI-compatible Bionic endpoint]
  Prep[Python document worker: extraction, cleanup, OCR, exports]

  Browser -->|same-origin REST| API
  MCPClients[MCP clients] -->|HTTP JSON-RPC /mcp| MCP
  MCP --> API
  API --> H2
  API --> Files
  API -->|Spring AI OpenAI chat| ModelAPI
  API -->|bounded async ingestion jobs| Prep
```

### Component responsibilities

- **Frontend:** a static HTML/CSS/JavaScript application served by Spring Boot
  for the MVP. It calls the same-origin REST API and does not hold model or
  database credentials or connect directly to MCP or the model API.
- **API and orchestration:** Spring Boot application for REST endpoints,
  conversation/session handling, prompt construction, model selection,
  chat requests, health checks, and knowledge-base retrieval.
- **MCP server:** a loopback-only MCP JSON-RPC endpoint at `/mcp`, implemented
  in the Spring Boot application. It exposes narrow list/status/search/delete
  tools to compatible MCP clients and shares the application's knowledge-base
  services. Keep the tool contract independent of persistence so it can move
  to the Spring AI MCP server starter without changing clients.
- **Knowledge base:** H2 file storage for document/chunk metadata and
  searchable text, with originals stored outside the web root in a managed
  local directory. The first release uses bounded lexical retrieval rather
  than embeddings; PostgreSQL + pgvector and semantic retrieval are a planned
  upgrade once an embedding model is selected and available locally.
- **Model runtime:** Bionic's OpenAI-compatible endpoint on the host. Spring AI
  provider abstractions isolate chat and embedding operations so additional
  providers can be added later.
- **Document preparation:** Include a Python worker from the first release.
  It handles extraction and cleanup for PDF, DOCX, TXT, Markdown, and HTML;
  scanned PDFs use local OCR (for example Tesseract). The Spring Boot API
  creates and tracks ingestion jobs and communicates with the worker through
  a versioned local API or durable job queue. Keep worker concurrency and
  memory use bounded, and report missing OCR/runtime dependencies explicitly.

The MCP endpoint is hosted in the API process for a simple local installation.
The frontend does not speak MCP directly.

### Suggested repository organization

```text
backend/src/main/resources/static/  HTML, CSS, and JavaScript UI
backend/
  api/                    REST API and chat orchestration
  mcp/                    MCP JSON-RPC endpoint in the API
  shared/                 Shared domain contracts, if justified
document-worker/          Python extraction, cleanup, and OCR worker
deploy/                   Local compose/configuration
docs/                     Product, architecture, and run documentation
```

Use a Maven multi-module build for Java services if shared dependency and
release management benefits outweigh the added setup; otherwise separate
Spring Boot projects are acceptable. Avoid sharing persistence entities across
service boundaries.

## 7. Technology choices

| Area | Initial choice | Rationale / notes |
|---|---|---|
| Backend language | Java 21 LTS | Mature ecosystem and current Spring support |
| Backend framework | Spring Boot + Spring AI | REST and local chat-model abstraction |
| Model runtime | Bionic exposing an OpenAI-compatible API | Local chat inference; configured model defaults to Qwen 3.5 9B |
| Knowledge store | H2 embedded file database for the MVP | No Docker/database install needed; PostgreSQL + pgvector remains the planned semantic-search upgrade |
| Original files | Managed local filesystem directory | Simple local-first storage; outside web root, configurable data directory |
| Document processing | Python worker with format-specific readers and local OCR | Included from the start for normalization, cleanup, and scanned-PDF OCR |
| Frontend | Static HTML, CSS, and JavaScript | No separate Node build required; served same-origin by Spring Boot |
| UI styling | CSS variables and a small component system | Maintainable black/grey/neon-green visual system |
| Local packaging | Launcher script for app and worker | Bionic and model setup remain user-controlled |
| API contract | REST JSON and MCP JSON-RPC endpoint | Same-origin UI and local MCP clients |
| Testing | JUnit/Spring integration tests and Python unit tests | Cover API, settings, ingestion, and extraction |

Pin mutually compatible Spring Boot and Spring AI releases during
implementation and use their supported dependency management rather than
mixing independently selected versions.

### Storage evolution

The runnable MVP uses H2 file storage for metadata and text chunks, which keeps
local startup straightforward and avoids requiring Docker. Retrieval currently
scores indexed chunks by overlapping query terms; it is not semantic vector
search. PostgreSQL + pgvector is the planned next step when a local embedding
model and migration path are selected. Keep persistence and retrieval behind
service boundaries so the MCP tools and REST contract remain stable.

## 8. Data and API outline

### Main records

- **KnowledgeBase:** one logical local library; settings are stored once in
  application configuration.
- **Document:** id, knowledge-base id (the one local knowledge base),
  original filename, stored path/key,
  media type, size, checksum, state, version, timestamps, extraction summary,
  failure reason.
- **IngestionJob:** id, document id/version, state, progress stage, timestamps,
  retry count, structured error.
- **Chunk:** id, document id/version, ordinal, extracted text and citation
  metadata. Embeddings are deferred until vector retrieval is implemented.
- **Conversation / Message:** ids, role, content,
  timestamps, citations, model/provider metadata as appropriate.
- **GeneratedArtifact:** id, conversation id, format, content/storage key,
  created timestamp.

Persist chat history locally with a user-facing clear/delete action and
configurable retention. Use 30 days as the initial default and offer 7-day,
30-day, 90-day, and never-expire choices. Document retention is separate:
uploaded documents remain until the user deletes them or removes the whole
knowledge base. Do not retain prompts or document content in diagnostic logs.

### Initial REST surface

- `GET /api/health` — application, database, worker, and model-runtime status.
- `GET /api/documents` and `POST /api/documents` — list or upload documents.
- `GET /api/documents/{id}` — document and ingestion status.
- `POST /api/documents/{id}/retry` — retry a failed ingestion.
- `DELETE /api/documents/{id}` — remove source file and indexed chunks.
- `POST /api/chat` — question or drafting request.
- `GET|PATCH /api/settings` — local conversation-retention preference.
- `GET|PATCH /api/knowledge-base/settings` — validated retrieval settings.
- `POST /api/export` — export generated text as PDF, DOCX, TXT, Markdown, or
  HTML.
- `POST /mcp` — MCP JSON-RPC initialize, list tools, and call tools.

The exact paths and payloads are implementation details to settle in OpenAPI.
Use bounded pagination, request limits, explicit validation errors, and a
stable error schema.

### Initial MCP tool surface

- `list_documents`
- `get_document_status`
- `search_documents` (bounded lexical search in the MVP; semantic retrieval
  planned)
- `get_knowledge_base_settings`

MCP tools should return structured results, not unbounded full document
contents. Retrieval should return a limited set of passages with stable
citation metadata. Model-facing tool schemas must be narrow and deterministic.

## 9. Knowledge-base settings

Expose settings that users can understand and that the implementation can
validate, for example:

- Chunk size and overlap (with documented unit and allowed range).
- Retrieval top-K and minimum keyword overlap.
- Supported ingestion formats (PDF, DOCX, TXT, Markdown, HTML) and OCR status.
- Embedding model and semantic retrieval are deferred; the chat model is not
  assumed to also support embeddings.

Display which settings require re-ingestion. Do not expose arbitrary SQL,
filesystem paths, raw server configuration, model prompts with secrets, or
unvalidated numeric values. The local OpenAI-compatible chat endpoint may use a
local API key if the model runtime requires one; do not expose credentials to
the browser.

## 10. Operational and quality requirements

- **Local-first:** no document or prompt leaves the machine in the default
  configuration. Clearly label any future remote provider before enabling it.
- **Resource-aware:** initially limit uploads to 50 MB per file and 200 MB per
  batch, with no more than 10 files per batch. Configure bounded processing
  concurrency, chunk limits, OCR page limits, and model context limits
  appropriate for a 16 GB laptop. Avoid loading whole large documents into
  memory. Make upload limits explicit in the UI and configurable within safe
  application-level ceilings.
- **Reliability:** ingestion states survive API restarts; retries are
  idempotent; database migrations are versioned; failed stages are visible.
- **Responsiveness:** upload acknowledgement is fast; ingestion is asynchronous;
  chat streams output where supported. Establish measurable latency targets
  after benchmarking representative local files/models.
- **Accessibility:** keyboard-accessible controls, semantic landmarks, focus
  visibility, sufficient contrast, and screen-reader status announcements.
- **Portability:** configurable local data directory and ports; no assumption
  that the project path or user home directory is writable for data.
- **Observability:** structured operational logs, health checks, and ingestion
  job diagnostics without logging raw document text, prompts, or secrets.
- **Compatibility:** document tested macOS version, Apple Silicon setup, Java,
  Docker, and Bionic/model runtime versions once established.

## 11. Security and privacy baseline

- Bind local services to loopback by default; do not open them to a LAN or
  public interface unless explicitly configured.
- Restrict browser origins and validate requests, upload types, and sizes.
- Store uploaded files outside the static frontend directory; generate safe
  storage names rather than trusting supplied paths.
- Treat extracted document text as untrusted input. Defend prompts against
  document-based instruction injection; retrieved text is evidence, not system
  instruction.
- Keep tool permissions least-privilege. The initial MCP server must not
  provide arbitrary filesystem, shell, or network access.
- Use parameterized persistence queries and enforce knowledge-base ownership
  at every relevant boundary, even in a single-user initial release.
- Explain local retention and provide document, conversation, and knowledge
  base deletion. Make conversation-history retention configurable with a
  visible default and cleanup behavior.

## 12. Delivery plan

### Phase 0 — Foundation

- Implement the agreed scope: one knowledge base; PDF (including scanned PDF),
  DOCX, TXT, Markdown, and HTML ingestion; Python processing and OCR; and
  50 MB per-file / 200 MB per-batch upload limits.
- Create frontend and Java project scaffolding, configuration conventions,
  Python worker scaffolding, health endpoints, formatting, and automated
  checks.
- Document one-command local startup and data locations.

### Phase 1 — Local shell and knowledge base

- Implement the visual shell, single-library document navigation, and
  knowledge-base settings screen.
- Implement embedded local persistence, document metadata, and managed
  original-file storage.
- Verify API, database, MCP, and model endpoint status.

### Phase 2 — Ingestion and upload UX

- Implement file validation, Python extraction and cleanup, scanned-PDF OCR,
  normalization, chunking, bounded local processing jobs, job state, progress,
  failure, retry, and lexical indexing.
- Add integration tests for supported formats, duplicate/retry behavior, and
  index replacement.
- Confirm ready documents become searchable only after successful indexing.

### Phase 3 — Search and grounded chat

- Implement MCP retrieval tools over the knowledge-base service and connect
  them to compatible local MCP clients.
- Add local model chat, citations, no-evidence behavior, and
  conversation UX.
- Evaluate lexical retrieval against a small curated test corpus. Add
  embedding/vector retrieval in the planned PostgreSQL + pgvector upgrade.

### Phase 4 — Drafting and export

- Add draft mode, source selection, editable result, citations/source notes,
  and PDF, DOCX, TXT, Markdown, and HTML export.
- Keep outputs separate from uploaded source files.

### Phase 5 — Configuration and retention

- Expose validated knowledge-base retrieval/ingestion settings and reindex
  behavior.
- Add configurable local conversation-history retention, defaulting to 30
  days, with clear/delete controls.
- Keep the initial deployment local. Revisit public/static hosting separately
  if it becomes a priority.

### Phase 6 — Provider and deployment expansion

- Add provider interfaces/configuration and a second provider only when
  selected, with explicit privacy and credential UX.
- Decide on a secured hosted backend, remote storage, authentication, and
  tenant isolation before enabling any remote use.
- Reassess storage and deployment at measured scale rather than prematurely
  introducing distributed infrastructure.

## 13. Definition of an initial usable release

- A human user can start the local services, check readiness, and use the one
  initialized knowledge base.
- PDF (including scanned PDF), DOCX, TXT, Markdown, and HTML files up to the
  defined upload limits can be uploaded; the UI reports accurate completion
  or failure, and completed files can be queried.
- Answers include traceable source passages, and a no-evidence query is not
  represented as a sourced fact.
- A user can generate and export a draft as PDF, DOCX, TXT, Markdown, or HTML
  without overwriting source documents.
- Settings are validated, persisted, and clearly identify reindex effects.
- Conversation history retention is configurable, with the documented default.
- Documents, prompts, and model inference remain local in the default setup.
- Automated tests cover the principal upload, ingestion, retrieval, citation,
  failure, retry, and deletion flows.

## 14. Agreed product decisions

These are the confirmed choices for the initial product plan:

1. **Human users:** product personas are people. AI models and MCP clients are
   system components, not the end-users described by those personas.
2. **Knowledge base:** one knowledge base contains all uploaded documents.
   Multiple knowledge bases are not part of the MVP.
3. **Ingestion formats:** PDF (including scanned PDFs with OCR), DOCX, TXT,
   Markdown, and HTML.
4. **Upload limits:** 50 MB per file, 200 MB total per batch, and up to 10
   files per batch initially; keep bounded, configurable limits.
5. **Generated exports:** PDF, DOCX, TXT, Markdown, and HTML. Export focuses
   on generated text content; it does not promise to reproduce arbitrary
   source-document layouts.
6. **Document processing:** Python worker included from the start, including
   local OCR support for scanned PDFs.
7. **Deployment:** prioritize the local application; GitHub Pages/public
   hosting is deferred and does not constrain the MVP.
8. **Conversation history:** stored locally with configurable retention,
   initially defaulting to 30 days; uploaded documents are retained until
   explicitly deleted.

The runnable MVP uses an embedded H2 database and lexical retrieval to avoid a
separate Docker/database installation. This deliberately differs from the
longer-term PostgreSQL + pgvector design: semantic search requires an embedding
model in addition to the Qwen chat model and is planned as a follow-up.

## 15. References for implementation

Select exact compatible versions at implementation time and verify against
official documentation:

- Spring Boot: https://spring.io/projects/spring-boot
- Spring AI: https://spring.io/projects/spring-ai
- Spring AI MCP: https://docs.spring.io/spring-ai/reference/api/mcp/mcp-overview.html
- PostgreSQL: https://www.postgresql.org/
- pgvector: https://github.com/pgvector/pgvector
- Apache Tika: https://tika.apache.org/
