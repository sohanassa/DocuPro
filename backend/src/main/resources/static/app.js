const $ = (selector) => document.querySelector(selector);
const views = { chat: $("#chatView"), library: $("#libraryView"), settings: $("#settingsView") };
let currentView = "chat";
let documents = [];
let toastTimer;

async function api(path, options = {}) {
  const response = await fetch(path, options);
  if (!response.ok) {
    let message = `Request failed (${response.status})`;
    try { message = (await response.json()).error || message; } catch {}
    throw new Error(message);
  }
  if (response.status === 204) return null;
  return response;
}

function showToast(message, isError = false) {
  const toast = $("#toast");
  toast.textContent = message;
  toast.classList.toggle("error", isError);
  toast.classList.add("show");
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => toast.classList.remove("show"), 3600);
}

function navigate(view) {
  currentView = view;
  Object.entries(views).forEach(([name, element]) => element.classList.toggle("hidden", name !== view));
  $("#pageTitle").textContent = view === "chat" ? "Chat" : view === "library" ? "Knowledge base" : "Settings";
  document.querySelectorAll(".nav-item").forEach((item) => item.classList.remove("active"));
  ({ chat: $("#chatNav"), library: $("#libraryNav"), settings: $("#settingsNav") })[view].classList.add("active");
  if (view === "library") refreshDocuments();
  if (view === "settings") refreshSettings();
}

$("#chatNav").addEventListener("click", () => navigate("chat"));
$("#libraryNav").addEventListener("click", () => navigate("library"));
$("#settingsNav").addEventListener("click", () => navigate("settings"));
$("#uploadTrigger").addEventListener("click", () => $("#fileInput").click());
$("#browseButton").addEventListener("click", () => $("#fileInput").click());
$("#refreshButton").addEventListener("click", refreshStatus);

function formatBytes(bytes) {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(0)} KB`;
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`;
}

function escapeHtml(value) {
  return String(value).replace(/[&<>"']/g, (char) => ({
    "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;"
  })[char]);
}

async function refreshDocuments() {
  try {
    const response = await api("/api/documents");
    documents = await response.json();
    renderDocuments();
  } catch (error) {
    showToast(error.message, true);
  }
}

function renderDocuments() {
  $("#docCount").textContent = documents.length;
  $("#libraryCount").textContent = `${documents.length} ${documents.length === 1 ? "file" : "files"}`;
  $("#libraryEmpty").classList.toggle("hidden", documents.length > 0);
  $("#documentList").innerHTML = documents.map((doc) => {
    const ext = (doc.filename.split(".").pop() || "FILE").slice(0, 4).toUpperCase();
    const status = doc.status === "ready" ? "Ready to search" : doc.status === "failed" ? "Ingestion failed" : "Processing";
    const error = doc.errorMessage ? ` title="${escapeHtml(doc.errorMessage)}"` : "";
    const retry = doc.status === "failed" ? `<button class="export-button retry-doc" data-retry="${escapeHtml(doc.id)}" title="${escapeHtml(doc.errorMessage || "Retry ingestion")}">Retry</button>` : "";
    return `<article class="document-row"><span class="file-icon">${escapeHtml(ext)}</span>
      <div class="document-meta"><strong title="${escapeHtml(doc.filename)}">${escapeHtml(doc.filename)}</strong>
      <small>${formatBytes(doc.sizeBytes)} · Added ${new Date(doc.createdAt).toLocaleDateString()}</small></div>
      ${retry}<span class="doc-status ${escapeHtml(doc.status)}"${error}>${status}</span>
      <button class="delete-doc" data-delete="${escapeHtml(doc.id)}" aria-label="Delete ${escapeHtml(doc.filename)}" title="Delete">×</button></article>`;
  }).join("");
  $("#documentList").querySelectorAll("[data-delete]").forEach((button) => {
    button.addEventListener("click", () => deleteDocument(button.dataset.delete));
  });
  $("#documentList").querySelectorAll("[data-retry]").forEach((button) => {
    button.addEventListener("click", () => retryDocument(button.dataset.retry));
  });
  $("#emptyHint").classList.toggle("hidden", documents.some((doc) => doc.status === "ready"));
}

async function deleteDocument(id) {
  const document = documents.find((item) => item.id === id);
  if (!window.confirm(`Delete "${document?.filename || "this document"}" and its indexed content?`)) return;
  try {
    await api(`/api/documents/${encodeURIComponent(id)}`, { method: "DELETE" });
    await refreshDocuments();
    showToast("Document deleted from your knowledge base.");
  } catch (error) {
    showToast(error.message, true);
  }
}

async function retryDocument(id) {
  try {
    const response = await api(`/api/documents/${encodeURIComponent(id)}/retry`, { method: "POST" });
    const result = await response.json();
    await refreshDocuments();
    const finished = await waitForIngestion(id);
    showToast(finished.status === "ready" ? `${finished.filename} is ready to search.` : finished.errorMessage || "Ingestion failed.", finished.status !== "ready");
  } catch (error) {
    showToast(error.message, true);
  }
}

const fileInput = $("#fileInput");
fileInput.addEventListener("change", () => uploadFiles([...fileInput.files]));
const dropZone = $("#dropZone");
dropZone.addEventListener("dragover", (event) => { event.preventDefault(); dropZone.classList.add("dragover"); });
dropZone.addEventListener("dragleave", () => dropZone.classList.remove("dragover"));
dropZone.addEventListener("drop", (event) => {
  event.preventDefault();
  dropZone.classList.remove("dragover");
  uploadFiles([...event.dataTransfer.files]);
});

async function uploadFiles(files) {
  fileInput.value = "";
  if (!files.length) return;
  if (files.length > 10 || files.reduce((total, file) => total + file.size, 0) > 200 * 1024 * 1024) {
    showToast("Choose up to 10 files with 200 MB total per batch.", true);
    return;
  }
  for (const file of files) {
    if (file.size > 50 * 1024 * 1024) {
      showToast(`${file.name} exceeds the 50 MB per-file limit.`, true);
      continue;
    }
    const row = document.createElement("article");
    row.className = "document-row";
    row.innerHTML = `<span class="file-icon">…</span><div class="document-meta"><strong>${escapeHtml(file.name)}</strong><small>Uploading and indexing · ${formatBytes(file.size)}</small></div><span class="doc-status processing">Processing</span>`;
    $("#documentList").prepend(row);
    $("#libraryEmpty").classList.add("hidden");
    try {
      const body = new FormData();
      body.append("file", file);
      const response = await api("/api/documents", { method: "POST", body });
      const result = await response.json();
      row.remove();
      await refreshDocuments();
      if (result.status === "processing") {
        const finished = await waitForIngestion(result.id);
        showToast(finished.status === "ready" ? `${file.name} is indexed and ready to search.` : `${file.name}: ${finished.errorMessage || "Ingestion failed."}`, finished.status !== "ready");
      } else {
        showToast(`${file.name}: ${result.errorMessage || "Ingestion failed."}`, true);
      }
    } catch (error) {
      row.remove();
      await refreshDocuments();
      showToast(`${file.name}: ${error.message}`, true);
    }
  }
}

async function waitForIngestion(id) {
  for (let attempt = 0; attempt < 300; attempt += 1) {
    await new Promise((resolve) => setTimeout(resolve, 1000));
    const response = await api(`/api/documents/${encodeURIComponent(id)}`);
    const document = await response.json();
    await refreshDocuments();
    if (document.status !== "processing") return document;
  }
  throw new Error("Ingestion is taking longer than expected. Check the document status and retry if needed.");
}

function loadHistory() {
  try {
    const history = JSON.parse(localStorage.getItem("docupro-history") || "[]");
    const days = Number(localStorage.getItem("docupro-retention") || 30);
    const fresh = history.filter((message) => days === -1 || Date.now() - message.timestamp < days * 86400000);
    localStorage.setItem("docupro-history", JSON.stringify(fresh));
    fresh.forEach(renderMessage);
  } catch {
    localStorage.removeItem("docupro-history");
  }
}

function saveMessage(message) {
  const history = JSON.parse(localStorage.getItem("docupro-history") || "[]");
  history.push({ ...message, timestamp: Date.now() });
  localStorage.setItem("docupro-history", JSON.stringify(history));
}

function renderMessage(message) {
  const block = document.createElement("div");
  block.className = `message ${message.role}`;
  if (message.role === "user") {
    block.innerHTML = `<div class="message-bubble">${escapeHtml(message.text)}</div>`;
  } else {
    const citations = (message.citations || []).map((citation) =>
      `<div class="citation"><strong>${escapeHtml(citation.filename)} · excerpt ${citation.excerptNumber}</strong><small>${escapeHtml(citation.excerpt)}</small></div>`
    ).join("");
    block.innerHTML = `<div class="message-label">DOCUPRO</div><div class="message-bubble">${escapeHtml(message.text)}</div>
      ${citations ? `<div class="citations">${citations}</div>` : ""}
      <div class="export-actions"><span class="message-label">EXPORT AS</span>${["pdf", "docx", "txt", "md", "html"].map((format) => `<button class="export-button" data-export="${format}">${format.toUpperCase()}</button>`).join("")}</div>`;
    block.querySelectorAll("[data-export]").forEach((button) => {
      button.addEventListener("click", () => exportAnswer(message.text, button.dataset.export));
    });
  }
  $("#messages").append(block);
  $("#welcome").classList.add("hidden");
  $("#chatScroll").scrollTop = $("#chatScroll").scrollHeight;
}

async function sendQuestion(text) {
  const question = text.trim();
  if (!question) return;
  $("#question").value = "";
  $("#question").style.height = "auto";
  const userMessage = { role: "user", text: question };
  saveMessage(userMessage);
  renderMessage(userMessage);
  $("#sendButton").disabled = true;
  const thinking = document.createElement("div");
  thinking.className = "thinking";
  thinking.textContent = "Searching your documents and thinking…";
  $("#messages").append(thinking);
  $("#chatScroll").scrollTop = $("#chatScroll").scrollHeight;
  try {
    const response = await api("/api/chat", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ question })
    });
    const result = await response.json();
    thinking.remove();
    const assistantMessage = { role: "assistant", text: result.answer, citations: result.citations || [] };
    saveMessage(assistantMessage);
    renderMessage(assistantMessage);
  } catch (error) {
    thinking.remove();
    const failure = { role: "assistant", text: `I couldn't complete that request. ${error.message}`, citations: [] };
    renderMessage(failure);
    showToast(error.message, true);
  } finally {
    $("#sendButton").disabled = false;
    $("#question").focus();
  }
}

$("#chatForm").addEventListener("submit", (event) => {
  event.preventDefault();
  sendQuestion($("#question").value);
});
$("#question").addEventListener("keydown", (event) => {
  if (event.key === "Enter" && !event.shiftKey) {
    event.preventDefault();
    $("#chatForm").requestSubmit();
  }
  if (event.key === "Enter" && event.shiftKey) {
    setTimeout(() => { event.target.style.height = "auto"; event.target.style.height = `${Math.min(event.target.scrollHeight, 160)}px`; }, 0);
  }
});
document.querySelectorAll("[data-prompt]").forEach((button) => button.addEventListener("click", () => sendQuestion(button.dataset.prompt)));

async function exportAnswer(text, format) {
  try {
    const response = await api("/api/export", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ text, format })
    });
    const blob = await response.blob();
    const link = document.createElement("a");
    link.href = URL.createObjectURL(blob);
    link.download = response.headers.get("Content-Disposition")?.match(/filename="([^"]+)"/)?.[1] || `docupro-draft.${format}`;
    link.click();
    URL.revokeObjectURL(link.href);
  } catch (error) {
    showToast(error.message, true);
  }
}

async function refreshStatus() {
  try {
    const response = await api("/api/health");
    const health = await response.json();
    $("#serviceLabel").textContent = "API ready";
    $("#serviceDot").classList.remove("offline");
    $(".pulse").classList.toggle("offline", health.modelRuntime !== "connected");
    $("#modelName").textContent = health.model;
    $("#settingsModel").textContent = health.model;
    $("#settingsEndpoint").textContent = health.modelBaseUrl;
    $("#modelState").textContent = health.modelRuntime === "connected" ? "Connected" : "Unavailable";
    $("#apiStatus").textContent = "Running";
    $("#databaseStatus").textContent = health.database;
    $("#workerStatus").textContent = health.worker === "connected" ? "Running" : "Unavailable";
  } catch {
    $("#serviceLabel").textContent = "API unavailable";
    $("#serviceDot").classList.add("offline");
    $(".pulse").classList.add("offline");
    $("#modelState").textContent = "Unavailable";
    $("#apiStatus").textContent = "Unavailable";
    $("#databaseStatus").textContent = "Unknown";
    $("#workerStatus").textContent = "Unknown";
  }
}

async function refreshSettings() {
  try {
    const [retentionResponse, knowledgeResponse] = await Promise.all([
      api("/api/settings"),
      api("/api/knowledge-base/settings")
    ]);
    const settings = await retentionResponse.json();
    const knowledgeSettings = await knowledgeResponse.json();
    $("#retentionSelect").value = String(settings.conversationRetentionDays);
    $("#topKSelect").value = String(knowledgeSettings.retrievalTopK);
    $("#minMatchesSelect").value = String(knowledgeSettings.minimumTermMatches);
    localStorage.setItem("docupro-retention", String(settings.conversationRetentionDays));
  } catch (error) {
    showToast(error.message, true);
  }
}

$("#saveKnowledgeSettings").addEventListener("click", async () => {
  try {
    await api("/api/knowledge-base/settings", {
      method: "PATCH",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        retrievalTopK: Number($("#topKSelect").value),
        minimumTermMatches: Number($("#minMatchesSelect").value)
      })
    });
    $("#knowledgeSettingsNotice").textContent = "Settings saved.";
  } catch (error) {
    showToast(error.message, true);
  }
});

$("#retentionSelect").addEventListener("change", async (event) => {
  const days = Number(event.target.value);
  try {
    await api("/api/settings", {
      method: "PATCH",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ conversationRetentionDays: days })
    });
    localStorage.setItem("docupro-retention", String(days));
    const messages = JSON.parse(localStorage.getItem("docupro-history") || "[]");
    const retained = messages.filter((message) => days === -1 || Date.now() - message.timestamp < days * 86400000);
    localStorage.setItem("docupro-history", JSON.stringify(retained));
    $("#settingsNotice").textContent = "Retention preference saved.";
  } catch (error) {
    showToast(error.message, true);
  }
});

$("#clearHistory").addEventListener("click", () => {
  if (!window.confirm("Clear all saved conversations from this browser?")) return;
  localStorage.removeItem("docupro-history");
  $("#messages").replaceChildren();
  $("#welcome").classList.remove("hidden");
  $("#settingsNotice").textContent = "Conversation history cleared.";
});

loadHistory();
refreshStatus();
refreshDocuments().catch(() => {});
