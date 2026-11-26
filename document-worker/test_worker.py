import unittest
import io

from docx import Document
from pypdf import PdfReader
from reportlab.lib.pagesizes import letter
from reportlab.pdfgen import canvas

from worker import extract, export_document, read_chunked


class WorkerTests(unittest.TestCase):
    def test_extracts_plain_text_and_normalizes_whitespace(self):
        result = extract("notes.txt", "text/plain", b"Hello   world\n\n\nfrom DocuPro")
        self.assertEqual(result["text"], "Hello   world\n\nfrom DocuPro")

    def test_extracts_html_without_script_content(self):
        result = extract(
            "notes.html",
            "text/html",
            b"<h1>Research</h1><script>ignore me</script><p>Useful text</p>",
        )
        self.assertIn("Research", result["text"])
        self.assertIn("Useful text", result["text"])
        self.assertNotIn("ignore me", result["text"])

    def test_markdown_export_is_utf8(self):
        content, extension, mime = export_document("# Draft\nCaf\u00e9", "markdown")
        self.assertEqual(extension, "md")
        self.assertEqual(mime, "text/markdown")
        self.assertEqual(content.decode("utf-8"), "# Draft\nCaf\u00e9")

    def test_rejects_unsupported_export(self):
        with self.assertRaises(ValueError):
            export_document("draft", "exe")

    def test_reads_chunked_http_body(self):
        body = io.BytesIO(b"4\r\ntest\r\n3\r\n123\r\n0\r\n\r\n")
        self.assertEqual(read_chunked(body, 16), b"test123")

    def test_rejects_oversized_chunked_http_body(self):
        body = io.BytesIO(b"5\r\n12345\r\n0\r\n\r\n")
        with self.assertRaises(OverflowError):
            read_chunked(body, 4)

    def test_docx_export_creates_readable_document(self):
        content, extension, mime = export_document("A local draft.\nSecond line.", "docx")
        document = Document(io.BytesIO(content))
        self.assertEqual(extension, "docx")
        self.assertIn("wordprocessingml", mime)
        self.assertEqual([paragraph.text for paragraph in document.paragraphs],
                         ["A local draft.", "Second line."])

    def test_extracts_docx_paragraphs(self):
        source = Document()
        source.add_paragraph("Important DOCX source passage.")
        file_buffer = io.BytesIO()
        source.save(file_buffer)
        result = extract("source.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                         file_buffer.getvalue())
        self.assertIn("Important DOCX source passage.", result["text"])

    def test_extracts_text_from_pdf(self):
        file_buffer = io.BytesIO()
        pdf = canvas.Canvas(file_buffer, pagesize=letter)
        pdf.drawString(48, 740, "Text from a searchable PDF document.")
        pdf.save()
        result = extract("source.pdf", "application/pdf", file_buffer.getvalue())
        self.assertIn("Text from a searchable PDF document.", result["text"])

    def test_pdf_export_creates_readable_document(self):
        content, extension, mime = export_document("A local draft.", "pdf")
        extracted = PdfReader(io.BytesIO(content)).pages[0].extract_text()
        self.assertEqual(extension, "pdf")
        self.assertEqual(mime, "application/pdf")
        self.assertIn("A local draft.", extracted)


if __name__ == "__main__":
    unittest.main()
