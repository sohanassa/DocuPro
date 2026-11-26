# DocuPro

DocuPro is a local-first document assistant. Upload documents into one private
knowledge base, ask questions with source citations, and export drafts. The
initial implementation runs as a Spring Boot web application with a local
Python document worker and Bionic's OpenAI-compatible model endpoint.

## Requirements

- Java 21 or newer
- Maven 3.9+
- Python 3.9+
- Bionic's local model service exposing an **OpenAI-compatible API**
- For scanned-PDF OCR: Tesseract OCR and Poppler installed on the host

The configured model is Bionic's `qwen3.5-9b-mlx` model identifier. If your
Bionic model list shows a different identifier, set `OPENAI_MODEL` accordingly.

## Start locally

1. Make sure Bionic is running and exposes its OpenAI-compatible API at
   `http://localhost:1234/v1`.
2. Set overrides if necessary:

   ```sh
   export OPENAI_BASE_URL=http://localhost:1234/v1
   export OPENAI_MODEL=qwen3.5-9b-mlx
   ```

3. Start DocuPro:

   ```sh
   ./run-local.sh
   ```

4. Open [http://127.0.0.1:8080](http://127.0.0.1:8080).

The launcher creates a Python virtual environment and installs the document
worker dependencies. Stop the application with Ctrl+C. The local database is
created under `.data/`; uploaded originals are retained under
`.data/documents/`, outside the web root, until the document is deleted.

### OCR setup

The Python dependencies include `pdf2image` and `pytesseract`. Install the
native OCR programs separately on macOS:

```sh
brew install tesseract poppler
```

PDFs containing embedded text do not need OCR. Scanned PDFs require these
programs; DocuPro reports a useful ingestion error if OCR is unavailable.

## Use

- **Knowledge base:** upload PDF, DOCX, TXT, Markdown, or HTML documents. The
  initial limits are 50 MB each, 10 files and 200 MB total per batch.
- **Chat:** ask about uploaded material. Answers include the retrieved source
  passages. If no passages match, DocuPro says so rather than inventing a
  source-grounded answer.
- **Export:** generated responses can be downloaded as PDF, DOCX, TXT,
  Markdown, or HTML. PDF and DOCX exports use the Python worker.
- **Settings:** configure local conversation retention (7, 30, 90 days, or
  never). Chat history lives in browser local storage; source files and
  extracted text live locally in the H2 database. Adjust retrieval result
  count and minimum matching terms in Knowledge Base settings.
- **MCP:** the local Spring application exposes JSON-RPC MCP tools at
  `POST /mcp` (`tools/list` and `tools/call`). Available tools are
  `list_documents`, `get_document_status`, `search_documents`, and
  `get_knowledge_base_settings`. Document deletion remains a user action in
  the web app.

The database currently uses H2 file storage and lexical retrieval so the MVP
can run without Docker or a separate database service. Semantic embeddings and
PostgreSQL/pgvector are planned follow-up work. The ingestion and model
integration run locally; the browser is served by Spring Boot and makes no
third-party font or analytics requests.

## Configuration

| Variable | Default | Purpose |
|---|---|---|
| `PORT` | `8080` | Spring Boot HTTP port |
| `DOCUPRO_DATA_DIR` | `../.data` (from `backend/`) | H2 database directory |
| `OPENAI_BASE_URL` | `http://localhost:1234/v1` | OpenAI-compatible model API base URL |
| `OPENAI_MODEL` | `qwen3.5-9b-mlx` | Chat model identifier |
| `OPENAI_API_KEY` | `local` | Optional API key for local endpoints that require one |
| `OPENAI_CHAT_COMPLETIONS_PATH` | `/chat/completions` | Chat completions path appended to the base URL |
| `DOCUMENT_WORKER_URL` | `http://127.0.0.1:8765` | Local Python worker URL |

Services bind to loopback by default. Do not expose them to the LAN or internet
without adding authentication and access controls.

## Test

```sh
cd backend && mvn test
cd ../document-worker && .venv/bin/python -m unittest -v
```

The Java test suite exercises API/document functionality without requiring a
running model. End-to-end chat requires the configured local model service.
