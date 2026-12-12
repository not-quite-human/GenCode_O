#!/usr/bin/env python3
"""
Sahte OpenCode (v2 API alt kümesi) — GenCode proxy'sini model/API anahtarı olmadan denemek için.

Gerçek OpenCode'un yerine 127.0.0.1:4096'da çalışır (Termux'ta `pkg install python`).
Uç adları ve gövdeler opencode `packages/protocol/openapi.json` dosyasından alınmıştır.
Yönerge metninde "izin" geçerse sahte bir izin isteği (permission.asked) üretir ve yanıt bekler.

Sağlayıcı geçişini (failover) denemek için sahte 429:
  - FAKE_QUOTA=google,openrouter   bu sağlayıcıların modelleri her yönergede kota hatası verir
                                   (session.step.failed + session.execution.failed, type=provider.quota, status=429)
  - FAKE_RATE_LIMIT=groq           bu sağlayıcı hız sınırına takılır (session.retry.scheduled, type=provider.rate-limit,
                                   status=429, retryAfterMs=30000; kesilmezse ~3 sn sonra execution.failed)
  - Yönerge metninde "429" geçerse o anki sağlayıcı bir kez kota hatası verir.
  - Çalışırken değiştirmek için:  POST /fake/quota  {"quota":["google"],"rate_limit":[]}
  - GET /api/model ve /api/provider sahte bir model kataloğu döndürür (Modeller ekranı "Model ekle" listesi).

Kullanım:  OPENCODE_PASSWORD=sifre FAKE_QUOTA=google python3 fake_opencode.py [port]
"""
import base64, json, os, queue, re, sys, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PASSWORD = os.environ.get("OPENCODE_PASSWORD", "")
PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 4096
DIR = "/root/proje"

lock = threading.Lock()
sessions, pending, running, waiters, subs = {}, {}, set(), {}, []
counter = [0]

PROVIDERS = [
    {"id": "google", "name": "Google", "activation": "auto", "package": "fake"},
    {"id": "openrouter", "name": "OpenRouter", "activation": "auto", "package": "fake"},
    {"id": "groq", "name": "Groq", "activation": "auto", "package": "fake"},
    {"id": "opencode", "name": "OpenCode Zen", "activation": "auto", "package": "fake"},
]
MODELS = [
    {"id": "gemini-2.5-flash", "providerID": "google", "name": "Gemini 2.5 Flash", "enabled": True},
    {"id": "gemini-2.5-pro", "providerID": "google", "name": "Gemini 2.5 Pro", "enabled": True},
    {"id": "deepseek/deepseek-chat-v3:free", "providerID": "openrouter", "name": "DeepSeek V3 (free)", "enabled": True},
    {"id": "llama-3.3-70b-versatile", "providerID": "groq", "name": "Llama 3.3 70B", "enabled": True},
    {"id": "big-pickle", "providerID": "opencode", "name": "Big Pickle", "enabled": True},
    {"id": "disabled-model", "providerID": "groq", "name": "Kapalı", "enabled": False},
]
def env_set(name):
    return {p.strip() for p in os.environ.get(name, "").split(",") if p.strip()}
QUOTA, RATE_LIMIT = env_set("FAKE_QUOTA"), env_set("FAKE_RATE_LIMIT")

def nid(prefix):
    counter[0] += 1
    return f"{prefix}_{counter[0]:04d}"

def emit(type_, data):
    ev = {"id": nid("evt"), "created": int(time.time() * 1000), "type": type_, "data": data}
    with lock:
        for q in list(subs):
            q.put(ev)

def session_info(sid):
    return sessions[sid]

def provider_of(sid):
    return (sessions.get(sid, {}).get("model") or {}).get("providerID")

def fail_quota(sid, mid, provider):
    err = {"type": "provider.quota", "status": 429,
           "message": f"[{provider}] You exceeded your current quota, please check your plan and billing details.",
           "response": {"body": json.dumps({"error": {"code": 429, "status": "RESOURCE_EXHAUSTED"}})}}
    emit("session.step.failed", {"sessionID": sid, "assistantMessageID": mid, "error": err})
    running.discard(sid)
    emit("session.execution.failed", {"sessionID": sid, "error": {k: v for k, v in err.items() if k != "response"}})

def fail_rate_limit(sid, mid, provider, run):
    err = {"type": "provider.rate-limit", "status": 429, "retryAfterMs": 30000,
           "message": f"[{provider}] Rate limit reached for requests"}
    alive = lambda: sid in running and runs.get(sid) == run  # GenCode kestiyse (interrupt) dur
    for attempt in (2, 3, 4):
        if not alive(): return
        emit("session.retry.scheduled", {"sessionID": sid, "assistantMessageID": mid, "attempt": attempt,
             "at": int(time.time() * 1000) + 1000, "error": err})
        time.sleep(1)
    if alive():
        running.discard(sid)
        emit("session.execution.failed", {"sessionID": sid, "error": err})

runs = {}

def run_agent(sid, text):
    mid = nid("msg")
    run = runs[sid] = nid("run")
    running.add(sid)
    emit("session.execution.started", {"sessionID": sid})
    time.sleep(0.3)
    provider = provider_of(sid)
    if provider in QUOTA or "429" in text:
        return fail_quota(sid, mid, provider)
    if provider in RATE_LIMIT:
        return fail_rate_limit(sid, mid, provider, run)
    for i, w in enumerate(["Merhaba, ", "bu bir ", "sahte yanıt."]):
        emit("session.text.delta", {"sessionID": sid, "assistantMessageID": mid, "ordinal": 0, "delta": w})
        time.sleep(0.3)
    emit("session.text.ended", {"sessionID": sid, "assistantMessageID": mid, "ordinal": 0, "text": "Merhaba, bu bir sahte yanıt."})
    tid = nid("call")
    emit("session.tool.input.started", {"sessionID": sid, "assistantMessageID": mid, "id": tid, "name": "edit"})
    if "izin" in text:
        pid = nid("per")
        ev = threading.Event()
        waiters[pid] = [ev, None]
        req = {"id": pid, "sessionID": sid, "action": "edit", "resources": ["/root/proje/a.txt"],
               "message": "a.txt dosyası değiştirilecek"}
        pending[pid] = req
        emit("permission.asked", req)
        ev.wait(120)
        reply = waiters.pop(pid)[1] or "reject"
        pending.pop(pid, None)
        emit("permission.replied", {"sessionID": sid, "requestID": pid, "reply": reply})
        if reply == "reject":
            emit("session.tool.failed", {"sessionID": sid, "assistantMessageID": mid, "id": tid,
                 "error": {"type": "permission", "message": "Kullanıcı reddetti"}, "executed": False})
            emit("session.execution.interrupted" if sid not in running else "session.execution.succeeded", {"sessionID": sid, **({} if sid in running else {"reason": "user"})})
            running.discard(sid)
            return
    emit("session.tool.called", {"sessionID": sid, "assistantMessageID": mid, "id": tid,
         "input": {"path": "a.txt"}, "executed": True})
    time.sleep(0.3)
    emit("session.tool.success", {"sessionID": sid, "assistantMessageID": mid, "id": tid,
         "content": [{"type": "text", "text": "a.txt güncellendi"}], "executed": True})
    running.discard(sid)
    emit("session.execution.succeeded", {"sessionID": sid})

class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(self, *a): pass

    def authed(self):
        if not PASSWORD: return True
        m = re.match(r"Basic (.+)", self.headers.get("Authorization", ""))
        if not m: return False
        try: return base64.b64decode(m.group(1)).decode() == f"opencode:{PASSWORD}"
        except Exception: return False

    def send(self, code, obj=None):
        body = b"" if obj is None else json.dumps(obj).encode()
        self.send_response(code)
        if obj is not None: self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers(); self.wfile.write(body)

    def body(self):
        n = int(self.headers.get("Content-Length") or 0)
        return json.loads(self.rfile.read(n) or b"{}") if n else {}

    def route(self, method):
        if not self.authed():
            return self.send(401, {"_tag": "UnauthorizedError", "message": "Authentication required"})
        p = self.path.split("?")[0]
        if method == "GET" and p == "/api/info": return self.send(200, {"version": "fake-2.4.3", "pid": os.getpid()})
        if method == "GET" and p == "/api/model/default": return self.send(200, {"data": None, "location": {"directory": DIR}})
        if method == "GET" and p == "/api/model": return self.send(200, {"data": MODELS, "location": {"directory": DIR}})
        if method == "GET" and p == "/api/provider": return self.send(200, {"data": PROVIDERS, "location": {"directory": DIR}})
        if method == "POST" and p == "/fake/quota":
            b = self.body()
            QUOTA.clear(); QUOTA.update(b.get("quota", [])); RATE_LIMIT.clear(); RATE_LIMIT.update(b.get("rate_limit", []))
            return self.send(200, {"quota": sorted(QUOTA), "rate_limit": sorted(RATE_LIMIT)})
        if method == "GET" and p == "/api/session": return self.send(200, {"data": list(sessions.values()), "cursor": {}})
        if method == "POST" and p == "/api/session":
            b = self.body(); sid = nid("ses"); now = int(time.time() * 1000)
            sessions[sid] = {"id": sid, "projectID": "prj_1", "title": b.get("title") or "Yeni oturum",
                "cost": 0, "tokens": {"input": 0, "output": 0, "reasoning": 0, "cache": {"read": 0, "write": 0}},
                "time": {"created": now, "updated": now}, "location": (b.get("location") or {"directory": DIR}),
                **({"model": b["model"]} if b.get("model") else {})}
            emit("session.created", {"sessionID": sid, "projectID": "prj_1", "location": sessions[sid]["location"], "title": sessions[sid]["title"], "slug": sid, "version": "fake"})
            return self.send(200, {"data": sessions[sid]})
        m = re.fullmatch(r"/api/session/([^/]+)/(model|prompt|interrupt)", p)
        if method == "POST" and m:
            sid, act = m.groups()
            if sid not in sessions: return self.send(404, {"_tag": "SessionNotFoundError", "sessionID": sid, "message": "Session not found"})
            if act == "model":
                sessions[sid]["model"] = self.body()["model"]; return self.send(204)
            if act == "interrupt":
                was = sid in running; running.discard(sid)
                if was: emit("session.execution.interrupted", {"sessionID": sid, "reason": "user"})
                return self.send(200, {"interrupted": was})
            b = self.body(); text = b.get("text", "")
            threading.Thread(target=run_agent, args=(sid, text), daemon=True).start()
            return self.send(200, {"data": {"id": nid("msg"), "sessionID": sid, "time": {"created": int(time.time()*1000)}, "type": "user", "payload": {"text": text}, "delivery": "steer"}})
        m = re.fullmatch(r"/api/session/([^/]+)/permission/([^/]+)/reply", p)
        if method == "POST" and m:
            _, pid = m.groups()
            if pid not in waiters: return self.send(404, {"_tag": "PermissionNotFoundError", "requestID": pid, "message": "Permission request not found"})
            waiters[pid][1] = self.body().get("decision"); waiters[pid][0].set(); return self.send(204)
        if method == "GET" and p == "/api/permission/request":
            return self.send(200, {"data": list(pending.values()), "location": {"directory": DIR}})
        if method == "GET" and p == "/api/event": return self.sse()
        self.send(404, {"_tag": "NotFound", "message": f"{method} {p}"})

    def sse(self):
        q = queue.Queue()
        self.send_response(200)
        for k, v in {"Content-Type": "text/event-stream", "Cache-Control": "no-cache, no-transform", "Connection": "close"}.items():
            self.send_header(k, v)
        self.end_headers()
        self.close_connection = True
        with lock: subs.append(q)
        try:
            self.wfile.write(f"data: {json.dumps({'id': nid('evt'), 'type': 'server.connected', 'data': {'stream': 'fake'}})}\n\n".encode()); self.wfile.flush()
            while True:
                try: ev = q.get(timeout=15); self.wfile.write(f"data: {json.dumps(ev)}\n\n".encode())
                except queue.Empty: self.wfile.write(b": heartbeat\n\n")
                self.wfile.flush()
        except (BrokenPipeError, ConnectionResetError): pass
        finally:
            with lock:
                if q in subs: subs.remove(q)

    def do_GET(self): self.route("GET")
    def do_POST(self): self.route("POST")

if __name__ == "__main__":
    print(f"Sahte OpenCode 127.0.0.1:{PORT} (parola: {'var' if PASSWORD else 'yok'}; "
          f"kota: {sorted(QUOTA) or '-'}; hız sınırı: {sorted(RATE_LIMIT) or '-'})", flush=True)
    ThreadingHTTPServer(("127.0.0.1", PORT), H).serve_forever()
