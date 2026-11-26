#!/usr/bin/env python3
"""Local document extraction and export worker for DocuPro."""

import base64
import binascii
import html
import json
import os
import re
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from html.parser import HTMLParser
from urllib.parse import urlparse

MAX_BODY = 75 * 1024 * 1024
MAX_FILE = 50 * 1024 * 1024


class TextExtractor(HTMLParser):
    def __init__(self):
        super().__init__()
        self.parts = []
        self.hidden_depth = 0

    def handle_starttag(self, tag, attrs):
        if tag in ("script", "style", "noscript"):
            self.hidden_depth += 1
        elif tag in ("p", "div", "br", "li", "tr", "h1", "h2", "h3"):
            self.parts.append("\n")

    def handle_endtag(self, tag):
        if tag in ("script", "style", "noscript") and self.hidden_depth:
            self.hidden_depth -= 1
        elif tag in ("p", "div", "li", "tr"):
            self.parts.append("\n")

    def handle_data(self, data):
        if not self.hidden_depth:
            self.parts.append(data)


def extract(filename, content_type, payload):
    suffix = os.path.splitext(filename.lower())[1]
    warnings = []
    extracted_by = "python"
    if suffix in (".txt", ".md", ".markdown"):
        text = payload.decode("utf-8-sig", errors="replace")
        if suffix in (".md", ".markdown"):
            text = re.sub(r"!\[([^\]]*)\]\([^)]*\)", r"\1", text)
            text = re.sub(r"\[([^\]]+)\]\([^)]*\)", r"\1", text)
            text = re.sub(r"(?m)^\s{0,3}([#>*+-]|\d+\.)\s*", "", text)
            text = re.sub(r"[*_`~]", "", text)
    elif suffix in (".html", ".htm"):
        parser = TextExtractor()
        parser.feed(payload.decode("utf-8-sig", errors="replace"))
        text = " ".join(" ".join(parser.parts).split())
    elif suffix == ".docx":
        from docx import Document

        import io

        document = Document(io.BytesIO(payload))
        paragraphs = [paragraph.text for paragraph in document.paragraphs if paragraph.text.strip()]
        for table in document.tables:
            paragraphs.extend(" | ".join(cell.text for cell in row.cells) for row in table.rows)
        text = "\n".join(paragraphs)
    elif suffix == ".pdf":
        from pypdf import PdfReader

        import io

        reader = PdfReader(io.BytesIO(payload))
        pages = [page.extract_text() or "" for page in reader.pages]
        text = "\n".join(pages)
        if len(text.strip()) < 10:
            try:
                from pdf2image import convert_from_bytes
                import pytesseract

                images = convert_from_bytes(payload, first_page=1, last_page=30, dpi=160)
                ocr_text = "\n".join(pytesseract.image_to_string(image) for image in images)
                if ocr_text.strip():
                    text = ocr_text
                    extracted_by = "python-ocr"
                else:
                    warnings.append("OCR ran but did not find readable text.")
            except ImportError:
                warnings.append(
                    "This PDF appears scanned. Install pdf2image, pytesseract, Poppler, and Tesseract OCR to extract its text."
                )
            except Exception as exc:
                warnings.append("Scanned-PDF OCR failed: " + str(exc)[:300])
    else:
        raise ValueError("Supported file types: PDF, DOCX, TXT, Markdown, and HTML.")

    cleaned = re.sub(r"[ \t]+\n", "\n", text)
    cleaned = re.sub(r"\n{3,}", "\n\n", cleaned).strip()
    if not cleaned:
        raise ValueError("No readable text was extracted. Check the file or OCR setup.")
    if warnings and extracted_by != "python-ocr" and suffix == ".pdf" and len(cleaned) < 10:
        raise ValueError(warnings[0])
    return {"text": cleaned, "extractedBy": extracted_by, "warnings": warnings}


def export_document(text, output_format):
    output_format = output_format.lower()
    safe_text = text or ""
    if output_format in ("txt", "md", "markdown"):
        mime = "text/markdown" if output_format in ("md", "markdown") else "text/plain"
        extension = "md" if output_format in ("md", "markdown") else "txt"
        return safe_text.encode("utf-8"), extension, mime
    if output_format == "html":
        body = "".join("<p>" + html.escape(line) + "</p>" for line in safe_text.splitlines())
        content = ("<!doctype html><html lang=\"en\"><meta charset=\"utf-8\"><title>DocuPro draft</title>"
                   "<body>" + body + "</body></html>")
        return content.encode("utf-8"), "html", "text/html"
    if output_format == "docx":
        from docx import Document
        import io

        document = Document()
        for paragraph in safe_text.splitlines():
            document.add_paragraph(paragraph)
        output = io.BytesIO()
        document.save(output)
        return output.getvalue(), "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    if output_format == "pdf":
        from reportlab.lib.pagesizes import letter
        from reportlab.pdfgen import canvas
        import io

        output = io.BytesIO()
        pdf = canvas.Canvas(output, pagesize=letter)
        width, height = letter
        y = height - 48
        for line in safe_text.splitlines() or [""]:
            for segment in [line[i:i + 95] for i in range(0, max(1, len(line)), 95)]:
                if y < 48:
                    pdf.showPage()
                    y = height - 48
                pdf.drawString(48, y, segment.encode("latin-1", errors="replace").decode("latin-1"))
                y -= 14
        pdf.save()
        return output.getvalue(), "pdf", "application/pdf"
    raise ValueError("Export format must be PDF, DOCX, TXT, Markdown, or HTML.")


def read_chunked(stream, max_size):
    body = bytearray()
    while True:
        line = stream.readline()
        if not line:
            raise ValueError("Unexpected end of chunked request.")
        size = int(line.split(b";", 1)[0].strip(), 16)
        if size == 0:
            while stream.readline() not in (b"\r\n", b"\n", b""):
                pass
            return bytes(body)
        if len(body) + size > max_size:
            raise OverflowError("Request body exceeds the allowed size.")
        chunk = stream.read(size)
        if len(chunk) != size or stream.read(2) != b"\r\n":
            raise ValueError("Malformed chunked request.")
        body.extend(chunk)


class Handler(BaseHTTPRequestHandler):
    server_version = "DocuProWorker/0.1"

    def do_GET(self):
        if urlparse(self.path).path == "/health":
            self.send_json(200, {"status": "ok"})
        else:
            self.send_json(404, {"error": "Not found."})

    def do_POST(self):
        route = urlparse(self.path).path
        try:
            if self.headers.get("Transfer-Encoding", "").lower() == "chunked":
                raw_body = read_chunked(self.rfile, MAX_BODY)
            else:
                length = int(self.headers.get("Content-Length", "0"))
                if length <= 0 or length > MAX_BODY:
                    return self.send_json(413, {"error": "Request must be between 1 byte and 75 MB."})
                raw_body = self.rfile.read(length)
            data = json.loads(raw_body)
            if route == "/extract":
                filename = os.path.basename(data.get("filename", ""))
                payload = base64.b64decode(data["content_base64"], validate=True)
                if len(payload) > MAX_FILE:
                    return self.send_json(413, {"error": "Files must be 50 MB or smaller."})
                result = extract(filename, data.get("content_type", ""), payload)
                self.send_json(200, result)
            elif route == "/export":
                content, extension, mime = export_document(data.get("text", ""), data.get("format", ""))
                self.send_json(200, {
                    "filename": "docupro-draft." + extension,
                    "contentType": mime,
                    "contentBase64": base64.b64encode(content).decode("ascii"),
                })
            else:
                self.send_json(404, {"error": "Not found."})
        except OverflowError as exc:
            self.send_json(413, {"error": str(exc)})
        except (ValueError, KeyError, binascii.Error, json.JSONDecodeError) as exc:
            self.send_json(400, {"error": str(exc)[:500]})
        except Exception as exc:
            self.send_json(422, {"error": "Document processing failed: " + str(exc)[:400]})

    def send_json(self, status, value):
        body = json.dumps(value).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Access-Control-Allow-Origin", "http://127.0.0.1:8080")
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, fmt, *args):
        print("%s - %s" % (self.address_string(), fmt % args))


if __name__ == "__main__":
    host = os.environ.get("WORKER_HOST", "127.0.0.1")
    port = int(os.environ.get("WORKER_PORT", "8765"))
    print(f"DocuPro document worker listening on http://{host}:{port}")
    ThreadingHTTPServer((host, port), Handler).serve_forever()
