"""Starts the native-check executable and checks framework features over real sockets. Exits with 1 if any check fails."""
import base64
import gzip
import hashlib
import http.client
import io
import json
import os
import signal
import socket
import struct
import subprocess
import sys
import threading
import time
import zipfile
import zlib

HOST, PORT = "127.0.0.1", 8080
results = []


def check(name, condition, detail=""):
    results.append((name, bool(condition), detail))
    print(("PASS " if condition else "FAIL ") + name + (f" -- {detail}" if detail and not condition else ""), flush=True)


def request(method, path, body=None, headers=None):
    conn = http.client.HTTPConnection(HOST, PORT, timeout=10)
    conn.request(method, path, body=body, headers=headers or {})
    response = conn.getresponse()
    data = response.read()
    conn.close()
    return response, data


def multipart(fields, files, boundary="verifyboundary"):
    out = b""
    for name, value in fields.items():
        out += f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"\r\n\r\n{value}\r\n'.encode()
    for name, (filename, content) in files.items():
        out += f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"; filename="{filename}"\r\nContent-Type: application/octet-stream\r\n\r\n'.encode()
        out += content + b"\r\n"
    out += f"--{boundary}--\r\n".encode()
    return out, f"multipart/form-data; boundary={boundary}"


def start():
    log = open("/tmp/app.log", "w")
    started = time.monotonic()
    process = subprocess.Popen(["/app/native-check"], stdout=log, stderr=subprocess.STDOUT)
    while time.monotonic() - started < 15:
        try:
            response, _ = request("GET", "/health/live")
            if response.status == 200:
                return process, time.monotonic() - started
        except OSError:
            time.sleep(0.05)
        if process.poll() is not None:
            break
    return process, None


def check_http2():
    out = subprocess.run(["curl", "-sv", "--http2-prior-knowledge", "-o", "/dev/null", "-w", "%{http_version}", f"http://{HOST}:{PORT}/ping"],
                         capture_output=True, text=True, timeout=10)
    check("HTTP/2 h2c prior knowledge", out.stdout.strip() == "2", out.stdout)
    # Read the server's first SETTINGS frame after the client preface. SETTINGS_MAX_CONCURRENT_STREAMS has id 0x3.
    sock = socket.create_connection((HOST, PORT), timeout=5)
    sock.sendall(b"PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n" + bytes.fromhex("000000040000000000"))
    data = b""
    while len(data) < 9 or len(data) < 9 + int.from_bytes(data[:3], "big"):
        data += sock.recv(4096)
    sock.close()
    length, frame_type = int.from_bytes(data[:3], "big"), data[3]
    settings = {int.from_bytes(data[9 + i:11 + i], "big"): int.from_bytes(data[11 + i:15 + i], "big") for i in range(0, length, 6)}
    check("HTTP/2 SETTINGS announces max-concurrent-streams = 50", frame_type == 0x4 and settings.get(0x3) == 50, f"type={frame_type} {settings}")


def check_openapi():
    response, data = request("GET", "/openapi.json")
    check("OpenAPI document served", response.status == 200, str(response.status))
    doc = json.loads(data)
    op = doc["paths"]["/verify/products"]["get"]
    check("OpenAPI @ApiOperation summary and tags", op.get("summary") == "List products" and op.get("tags") == ["catalog"], json.dumps(op)[:300])
    check("OpenAPI repeatable @ApiResponse", op["responses"].get("409", {}).get("content", {}).get("application/json", {}).get("schema") == {"$ref": "#/components/schemas/Problem"}
          and op["responses"].get("503", {}).get("description") == "Unavailable", json.dumps(op["responses"]))
    check("OpenAPI parameter @Schema example", op["parameters"][0].get("example") == 20 and op["parameters"][0].get("description") == "Page size", json.dumps(op["parameters"]))
    product = doc["components"]["schemas"]["Product"]
    check("OpenAPI schema description and examples", product.get("description") == "A product"
          and product["properties"]["sku"].get("examples") == ["SKU-1"] and product["properties"]["stock"].get("examples") == [3], json.dumps(product))
    check("OpenAPI bearer security scheme", doc.get("security") == [{"bearerAuth": []}]
          and doc["components"]["securitySchemes"]["bearerAuth"]["scheme"] == "bearer", json.dumps(doc.get("components", {}).get("securitySchemes")))


def check_kotlin_collections():
    response, data = request("GET", "/verify/empty")
    check("JSON contains emptyList, emptyMap, and buildSet values", response.status == 200
          and json.loads(data) == {"items": [], "meta": {}, "tags": ["a"]}, f"{response.status} {data[:200]!r}")


def check_kotlin_pairs():
    response, data = request("GET", "/verify/pair")
    check("JSON contains the Pair fields", response.status == 200 and json.loads(data) == {"first": "a", "second": 1}, f"{response.status} {data[:200]!r}")
    response, data = request("GET", "/verify/triple")
    check("JSON contains the Triple fields", response.status == 200
          and json.loads(data) == {"first": "a", "second": 1, "third": True}, f"{response.status} {data[:200]!r}")


# Responses from the generated and built-in serializers on the JVM.
KOTLIN_TYPE_CASES = [
    ('GET', '/probe/duration', None, 200, '{"value":"PT1.500S"}'),
    ('GET', '/probe/uint', None, 200, '{"value":7,"big":9}'),
    ('GET', '/probe/char', None, 200, '{"value":"x"}'),
    ('GET', '/probe/range', None, 200, '{"value":{"start":1,"end":3}}'),
    ('GET', '/probe/arrays', None, 200, '{"ints":[1,2],"strings":["a"]}'),
    ('GET', '/probe/indexed', None, 200, '{"value":[{"index":0,"value":"a"},{"index":1,"value":"b"}]}'),
    ('GET', '/probe/pairs', None, 200, '{"value":[{"first":"a","second":1}]}'),
    ('GET', '/probe/uuid', None, 200, '{"value":"550e8400-e29b-41d4-a716-446655440000"}'),
    ('GET', '/probe/regex', None, 200, '{"value":"a+"}'),
    ('GET', '/probe/nullable', None, 200, '{"value":null}'),
    ('GET', '/probe/sku', None, 200, '{"value":"S-1"}'),
    ('GET', '/probe/reversed', None, 200, '[3,2,1]'),
    ('GET', '/probe/deque', None, 200, '[1,2]'),
    ('GET', '/probe/sequence-list', None, 200, '[1,2,3]'),
    ('GET', '/probe/unit', None, 200, ''),
    ('GET', '/probe/as-list', None, 200, '[1,2]'),
    ('GET', '/probe/with-default', None, 200, '{"a":1}'),
    ('GET', '/probe/more-ranges', None, 200, '{"longs":{"start":1,"end":2},"chars":{"start":"a","end":"b"},"doubles":{"start":1.0,"end":2.0}}'),
    ('GET', '/probe/instant', None, 200, '{"value":"1970-01-01T00:00:01Z"}'),
    ('POST', '/probe/duration', '{"value":3000000000}', 400, '{"status":400,"error":"Bad Request","message":"Missing or invalid value at \'value\' in JSON body","path":"/probe/duration"}'),
    ('POST', '/probe/uint', '{"value":7,"big":9}', 200, '{"value":7,"big":9}'),
    ('POST', '/probe/range', '{"value":{"start":1,"end":3}}', 200, '{"value":{"start":1,"end":3}}'),
    ('POST', '/probe/pairs', '{"value":[{"first":"a","second":1}]}', 200, '{"value":[{"first":"a","second":1}]}'),
    ('POST', '/probe/pair', '{"first":"a","second":1}', 200, '{"first":"a","second":1}'),
    ('POST', '/probe/sku', '{"value":"S-1"}', 200, '{"value":"S-1"}'),
    ('POST', '/probe/uuid', '{"value":"550e8400-e29b-41d4-a716-446655440000"}', 200, '{"value":"550e8400-e29b-41d4-a716-446655440000"}'),
]


def check_kotlin_types():
    mismatches = []
    for method, path, body, status, expected in KOTLIN_TYPE_CASES:
        headers = {"Content-Type": "application/json"} if body else {}
        response, data = request(method, path, body.encode() if body else None, headers)
        if response.status != status or data.decode() != expected:
            mismatches.append(f"{method} {path}: {response.status} {data[:120]!r}")
    check(f"Kotlin standard types match JVM responses ({len(KOTLIN_TYPE_CASES)} requests)", not mismatches, "; ".join(mismatches))


CONTACT = {"name": "Kim", "address": {"city": "Seoul", "zip": None}, "tags": ["a", "b"], "since": "2026-01-02"}
CSV_CONTACT = "name,address.city,address.zip,tags,since\nKim,Seoul,,a;b,2026-01-02\n"


def check_formats():
    for media_type in ("application/json", "text/csv", "application/cbor"):
        response, data = request("GET", "/formats/contact", headers={"Accept": media_type})
        check(f"Object is written as {media_type}", response.status == 200 and response.getheader("Content-Type").split(";")[0] == media_type
              and (media_type != "text/csv" or data.decode() == CSV_CONTACT), f"{response.status} {response.getheader('Content-Type')} {data[:300]!r}")
        if media_type == "text/csv":
            continue
        response, data = request("POST", "/formats/contact", data, {"Content-Type": media_type})
        check(f"Object is read from {media_type}", response.status == 200 and json.loads(data) == CONTACT, f"{response.status} {data[:300]!r}")
    response, _ = request("POST", "/formats/contact", b"name\nKim\n", {"Content-Type": "text/csv"})
    check("Content-Type outside @Consumes returns 415", response.status == 415, str(response.status))


def check_downloads():
    response, data = request("GET", "/formats/file")
    check("Path return value is sent as an attachment", response.status == 200 and data == b"0123456789" and response.getheader("Content-Type") == "application/pdf"
          and "report.pdf" in (response.getheader("Content-Disposition") or ""), f"{response.status} {dict(response.getheaders())} {data[:100]!r}")
    response, data = request("GET", "/formats/zip")
    archive = zipfile.ZipFile(io.BytesIO(data))
    check("ZIP response contains every entry", response.status == 200 and response.getheader("Content-Type") == "application/zip"
          and {name: archive.read(name) for name in archive.namelist()} == {"memo.txt": b"hello", "report.pdf": b"0123456789"}, f"{response.status} {archive.namelist()}")


def check_view():
    response, data = request("GET", "/formats/view")
    check("View is rendered by the TemplateEngine", response.status == 200 and response.getheader("Content-Type") == "text/html; charset=UTF-8"
          and data == b"<h1>page Kim</h1>", f"{response.status} {data[:200]!r}")


def check_multipart():
    content = os.urandom(2 * 1024 * 1024)
    body, content_type = multipart({"title": "big"}, {"file": ("big.bin", content)})
    response, data = request("POST", "/verify/upload", body, {"Content-Type": content_type})
    expected = f"big {len(content)} {hashlib.sha256(content).hexdigest()} {len(content)}"
    check("Multipart 2MB upload is spooled, read back intact, and moved by transferTo", response.status == 200 and data.decode() == expected, f"{response.status} {data[:200]!r}")
    check("Spool directory was created and is empty after the request", os.path.isdir("/tmp/uploads") and os.listdir("/tmp/uploads") == [],
          str(os.listdir("/tmp/uploads")) if os.path.isdir("/tmp/uploads") else "missing")

    body, content_type = multipart({"title": "huge"}, {"file": ("huge.bin", os.urandom(5 * 1024 * 1024 + 100))})
    response, _ = request("POST", "/verify/upload", body, {"Content-Type": content_type})
    check("Multipart file over max-file-size returns 413", response.status == 413, str(response.status))
    check("Spool directory is empty after a rejected upload", os.listdir("/tmp/uploads") == [], str(os.listdir("/tmp/uploads")))


def check_body_timeout():
    sock = socket.create_connection((HOST, PORT), timeout=10)
    sock.sendall(b"POST /verify/upload HTTP/1.1\r\nHost: x\r\nContent-Type: multipart/form-data; boundary=b\r\nContent-Length: 1000\r\n\r\n--b\r\n")
    started = time.monotonic()
    received = b""
    try:
        while True:
            chunk = sock.recv(4096)
            if not chunk:
                break
            received += chunk
    except socket.timeout:
        pass
    elapsed = time.monotonic() - started
    sock.close()
    check("Stalled streaming body closes the connection within 2 x body-read-timeout", elapsed < 3.0, f"{elapsed:.2f}s {received[:120]!r}")


def check_static():
    response, data = request("GET", "/data.txt")
    etag = response.getheader("ETag")
    check("Static file from classpath with ETag and Accept-Ranges", response.status == 200 and data == b"0123456789" and etag and response.getheader("Accept-Ranges") == "bytes",
          f"{response.status} {dict(response.getheaders())}")
    if response.status != 200:
        return
    response, _ = request("GET", "/data.txt", headers={"If-None-Match": etag})
    check("If-None-Match returns 304", response.status == 304, str(response.status))
    response, data = request("GET", "/data.txt", headers={"Range": "bytes=2-4"})
    check("Range returns 206 with Content-Range", response.status == 206 and data == b"234" and response.getheader("Content-Range") == "bytes 2-4/10",
          f"{response.status} {data!r} {response.getheader('Content-Range')}")
    response, _ = request("GET", "/data.txt", headers={"Range": "bytes=10-"})
    check("Unsatisfiable range returns 416", response.status == 416 and response.getheader("Content-Range") == "bytes */10", str(response.status))
    response, data = request("GET", "/app.js", headers={"Accept-Encoding": "gzip"})
    check("Precompressed .gz served with Content-Encoding and Vary", response.status == 200 and response.getheader("Content-Encoding") == "gzip"
          and response.getheader("Vary") == "Accept-Encoding" and gzip.decompress(data).startswith(b"console.log"), f"{response.status} {dict(response.getheaders())}")
    response, data = request("GET", "/app.js")
    check("Plain file served without Accept-Encoding", response.status == 200 and response.getheader("Content-Encoding") is None and data.startswith(b"console.log"))


def check_websocket_compression():
    sock = socket.create_connection((HOST, PORT), timeout=5)
    key = base64.b64encode(os.urandom(16)).decode()
    sock.sendall((f"GET /verify/echo HTTP/1.1\r\nHost: x\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: {key}\r\n"
                  "Sec-WebSocket-Version: 13\r\nSec-WebSocket-Extensions: permessage-deflate\r\n\r\n").encode())
    handshake = b""
    while b"\r\n\r\n" not in handshake:
        handshake += sock.recv(4096)
    head, rest = handshake.split(b"\r\n\r\n", 1)
    text = head.decode().lower()
    check("WebSocket handshake accepts permessage-deflate", text.startswith("http/1.1 101") and "sec-websocket-extensions: permessage-deflate" in text, text)
    if not text.startswith("http/1.1 101"):
        return
    compressor = zlib.compressobj(wbits=-15)
    payload = compressor.compress(b"hi") + compressor.flush(zlib.Z_SYNC_FLUSH)
    payload = payload[:-4]  # RFC 7692: drop the trailing 00 00 ff ff
    mask = os.urandom(4)
    masked = bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
    sock.sendall(bytes([0x80 | 0x40 | 0x1, 0x80 | len(masked)]) + mask + masked)
    data = rest
    while len(data) < 2 or len(data) < 2 + (data[1] & 0x7F):
        data += sock.recv(4096)
    rsv1 = data[0] & 0x40 != 0
    length = data[1] & 0x7F
    body = data[2:2 + length]
    reply = zlib.decompressobj(wbits=-15).decompress(body + b"\x00\x00\xff\xff") if rsv1 else body
    check("WebSocket reply is compressed (RSV1) and decodes to the echo", rsv1 and reply == b"echo:hi", f"rsv1={rsv1} {reply!r}")
    sock.close()


def check_graceful_shutdown(process):
    outcome = {}

    def slow():
        try:
            conn = http.client.HTTPConnection(HOST, PORT, timeout=15)
            conn.request("GET", "/verify/slow")
            response = conn.getresponse()
            outcome["status"], outcome["body"], outcome["connection"] = response.status, response.read(), response.getheader("Connection")
        except Exception as e:  # noqa: BLE001
            outcome["error"] = repr(e)

    worker = threading.Thread(target=slow)
    worker.start()
    time.sleep(0.5)
    process.send_signal(signal.SIGTERM)
    time.sleep(0.5)
    try:
        socket.create_connection((HOST, PORT), timeout=1).close()
        refused = False
    except OSError:
        refused = True
    check("New connections are refused after SIGTERM", refused)
    worker.join(15)
    check("In-flight request completes during graceful shutdown", outcome.get("status") == 200 and outcome.get("body") == b"slow done", str(outcome))
    check("In-flight response carries Connection: close", (outcome.get("connection") or "").lower() == "close", str(outcome))
    try:
        code = process.wait(10)
        check("Process exits after the request finishes", True)
    except subprocess.TimeoutExpired:
        process.kill()
        code = None
        check("Process exits after the request finishes", False, "timed out")
    log = open("/tmp/app.log").read()
    check("Shutdown log shows the grace period", "Vaxcer stopping" in log, log[-400:])
    return code


def main():
    process, startup = start()
    check("Native executable starts with the new settings", startup is not None, open("/tmp/app.log").read()[-2000:])
    if startup is None:
        process.kill()
        return 1
    print(f"startup to first health response: {startup * 1000:.0f} ms", flush=True)
    for step in (check_http2, check_openapi, check_kotlin_collections, check_kotlin_pairs, check_kotlin_types, check_formats, check_downloads, check_view, check_multipart, check_body_timeout, check_static, check_websocket_compression):
        try:
            step()
        except Exception as e:  # noqa: BLE001
            check(step.__name__ + " raised no exception", False, repr(e))
    check_graceful_shutdown(process)
    failed = [name for name, ok, _ in results if not ok]
    print(f"\n{len(results) - len(failed)}/{len(results)} checks passed", flush=True)
    if failed:
        print("---- application log ----\n" + open("/tmp/app.log").read()[-4000:], flush=True)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
