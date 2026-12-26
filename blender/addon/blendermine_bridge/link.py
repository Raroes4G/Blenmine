# SPDX-FileCopyrightText: 2026 Blenmine Authors
# SPDX-License-Identifier: GPL-3.0-or-later
"""The data link with Minecraft: a loopback socket carrying `[total][json size][json][blob]` messages.

Two threads move the bytes; everything that touches bpy happens in Blender's main thread."""
import json
import os
import queue
import socket
import struct
import threading
import time

import bpy

_socket = None
_incoming = queue.Queue()
_outgoing = queue.Queue(maxsize=4096)
_closed = threading.Event()
_handlers = {}
_direct = {}
_greetings = []
_pending_bytes = 0
_pending_lock = threading.Lock()


def on(kind):
    """Register the main-thread handler of a message."""
    def wrap(function):
        _handlers[kind] = function
        return function
    return wrap


def directly(kind):
    """For what cannot wait for the main thread, which may itself be waiting: run by the thread that reads."""
    def wrap(function):
        _direct[kind] = function
        return function
    return wrap


def connected():
    return _socket is not None and not _closed.is_set()


def pending_bytes():
    """Bytes waiting for Minecraft: producers slow down when it grows."""
    return _pending_bytes


def encode(message, blob=b""):
    head = json.dumps(message, separators=(",", ":")).encode("utf-8")
    return b"".join((struct.pack("<II", 4 + len(head) + len(blob), len(head)), head, blob))


def send(message, blob=b""):
    global _pending_bytes
    if not connected():
        return
    data = encode(message, blob)
    with _pending_lock:
        _pending_bytes += len(data)
    _outgoing.put(data)


def log(text):
    print("Blenmine:", text, flush=True)


def _write_loop():
    global _pending_bytes
    while not _closed.is_set():
        data = _outgoing.get()
        if data is None:
            return
        try:
            _socket.sendall(data)
        except OSError:
            _closed.set()
        with _pending_lock:
            _pending_bytes -= len(data)


def _read_exact(count):
    parts = []
    while count:
        part = _socket.recv(min(count, 1 << 20))
        if not part:
            raise OSError("closed")
        parts.append(part)
        count -= len(part)
    return b"".join(parts)


def _read_loop():
    try:
        while True:
            total, head = struct.unpack("<II", _read_exact(8))
            data = _read_exact(total - 4)
            message, blob = json.loads(data[:head].decode("utf-8")), data[head:]
            handler = _direct.get(message.get("type"))
            if handler is not None:
                handler(message, blob)
            else:
                _incoming.put((message, blob))
    except (OSError, ValueError):
        _closed.set()
        _incoming.put(({"type": "lost"}, b""))


def _pump():
    """Main thread: run the handlers of the messages that arrived."""
    busy = False
    try:
        while True:
            message, blob = _incoming.get_nowait()
            busy = True
            handler = _handlers.get(message.get("type"))
            if handler is None:
                log("unknown message " + str(message.get("type")))
                continue
            try:
                handler(message, blob)
            except Exception:
                import traceback
                traceback.print_exc()
                send({"type": "error", "text": traceback.format_exc()[-2000:], "request": message.get("request", 0)})
    except queue.Empty:
        pass
    return 0.005 if busy else 0.05  # more may follow at once


def start():
    global _socket
    port = os.environ.pop("BLENDERMINE_PORT", "")
    token = os.environ.pop("BLENDERMINE_TOKEN", "")
    if not port:
        return
    _socket = socket.create_connection(("127.0.0.1", int(port)), timeout=10)
    _socket.settimeout(None)
    _socket.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    threading.Thread(target=_write_loop, name="Blenmine writer", daemon=True).start()
    threading.Thread(target=_read_loop, name="Blenmine reader", daemon=True).start()
    send({
        "type": "hello",
        "token": token,
        "version": bpy.app.version_string,
        "backend": _backend(),
    })
    for greeting in _greetings:
        greeting()
    bpy.app.timers.register(_pump, first_interval=0.05, persistent=True)


def when_connected(function):
    """Run once, right after the hello."""
    _greetings.append(function)


def drain(seconds):
    """Wait until Minecraft has everything."""
    deadline = time.time() + seconds
    while pending_bytes() > 0 and connected() and time.time() < deadline:
        time.sleep(0.005)


def _backend():
    try:
        import gpu
        return gpu.platform.backend_type_get()
    except Exception:
        return "?"


def stop():
    if bpy.app.timers.is_registered(_pump):
        bpy.app.timers.unregister(_pump)
    _closed.set()
    _outgoing.put(None)
    if _socket is not None:
        _socket.close()
