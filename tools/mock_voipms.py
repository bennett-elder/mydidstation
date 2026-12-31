#!/usr/bin/env python3
"""A stand-in for the VoIP.ms REST endpoint, for exercising the app's polling.

    python3 tools/mock_voipms.py [--port 8765] [--delay-ms 0]

Point the app at it from Settings: long-press the "Sync" heading to reveal the
endpoint field, then enter http://10.0.2.2:8765/rest.php for an emulator.

A phone cannot reach it from the app as shipped: a release build refuses cleartext to any
host, and the debug config permits 10.0.2.2 alone, which is the emulator's alias for this
machine. A phone test needs this machine's LAN address added to
android/app/src/debug/res/xml/network_security_config.xml.

It answers getDIDsInfo, getMMS, getSMS, sendSMS, sendMMS and the voicemail methods with the
shapes the real API uses, and it can be told to misbehave, which is hard to arrange against
the real thing:

    curl -s localhost:8765/control/state
    curl -s "localhost:8765/control/inbound?did=5551234567&contact=5551110001&text=hello"
    curl -s "localhost:8765/control/mms?count=2&kind=image"

sendMMS is the one method here that the app calls on its way out. It keeps the base64 it is
given and serves it back at /media/sent-<id>, so a sent picture can be fetched and drawn
exactly as if it had come from VoIP.ms, which is what lets the app replace the local copy it
was showing with the server's copy once a poll returns the row. Pass the payload with
--form-string, not -F: curl reads anything after a semicolon in -F as a form modifier, and
the data URL is full of them.
    curl -s "localhost:8765/control/mms?kind=garbage"     # lies about its content type
    curl -s "localhost:8765/control/mms?kind=gone"        # the link has expired
    curl -s "localhost:8765/control/mms?kind=huge"        # 24 MB, to prove the cap
    curl -s "localhost:8765/control/voicemail?mailbox=1001&callerid=5551110009&duration=00:00:04"
    curl -s "localhost:8765/control/fail?code=522&count=2"
    curl -s "localhost:8765/control/delay?ms=1500"
    curl -s localhost:8765/control/reset

Attachments are served from `/media/<name>`, and the links handed out by getMMS are built
from the request's own host, so the emulator's 10.0.2.2 reaches this process too.

Every API call is logged with a timestamp, so the polling cadence is visible in
the terminal while you watch the app.

**It learns the wire registration, so `getRegistrationStatus` is truthful.** When
`tools/mock_sip.py` runs with `--api-url` pointing at this process, a granted REGISTER
posts to `/control/sip-registered` and an `Expires: 0` posts to `/control/sip-unregistered`,
filling the same `REGISTRATIONS` map that a manual `/control/register?account=...` fills.
The provider's second opinion therefore agrees with what actually registered, instead of
claiming nothing is registered for a line the SIP mock just granted. The two tools must run
together with `mock_sip.py --api-url http://localhost:8765` (the default), or the SIP side
never tells this side anything.
"""

import argparse
import base64
import io
import json
import math
import re
import struct
import threading
import time
import wave
import zlib
from datetime import datetime, timedelta
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse

LOCK = threading.Lock()

DIDS = [
    {
        "did": "5551234567",
        # description is the city/rate-center the number lives in and is not editable in
        # the web UI; note is the field a person can edit and is what the app should show
        # first when set.
        "description": "MIAMI, FL",
        "note": "Home phone",
        "routing": "account:100001_VoIP",
        "voicemail": "1001",
        "dialtime": "60",
        "pop": "16",
        "billing_type": "2",
        "cnam": "1",
        "sms_available": "1",
        "sms_enabled": "1",
        "sms_email": "mock@example.com",
        "sms_email_enabled": "0",
        "sms_url_callback": "",
        "sms_url_callback_enabled": "0",
        "smpp_enabled": "0",
    },
    {
        "did": "5559876543",
        # The number Nana calls us on. Only she has it, so SMS is disabled: nobody needs the
        # spam that a number nobody texts gets. It rings the kitchen phone on its own line.
        "description": "ATLANTA, GA",
        "note": "Nana's calls",
        "routing": "account:100002_VoIP",
        # Points at the same mailbox as the first DID on purpose: mailboxes are not tied
        # one-to-one to numbers, and pointing several at one box is a normal setup.
        "voicemail": "1001",
        "pop": "1",
        "billing_type": "2",
        "cnam": "0",
        "sms_available": "0",
        "sms_enabled": "0",
    },
    {
        "did": "5551112222",
        "description": "DALLAS, TX",
        "note": "Work phone",
        # Shares the office line with the home phone: the fan-in that is cheap to read.
        "routing": "account:100001_VoIP",
        "voicemail": "1001",
        "dialtime": "60",
        "pop": "16",
        "billing_type": "2",
        "cnam": "0",
        "sms_available": "0",
        "sms_enabled": "0",
    },
    {
        "did": "5550009999",
        # No note: this number has no friendly name set in the portal, so the app falls
        # back to the city description. That is the case worth seeing next to the others.
        "description": "TAMPA, FL",
        "routing": "voicemail:1001",
        # Not routable to a phone, which the app must show but refuse to select. It exists
        # for verification codes and nothing else, so it goes straight to voicemail.
        "voicemail": "1001",
        "pop": "16",
        "billing_type": "2",
        "cnam": "0",
        "sms_available": "1",
        "sms_enabled": "1",
    },
]

# Sub-accounts, as getSubAccounts reports them. Three on purpose: the office line carries the
# home and work numbers (the fan-in), the kitchen line carries Nana's calls, and the
# living-room line is spare so the multi-line path is exercisable beyond a single sub-account.
SUBS = [
    {
        "id": "100001",
        "account": "100001_VoIP",
        "description": "Office phone",
        "password": "mockpass1",
        "auth_type": "user",
        "device_type": "IP",
        "callerid_number": "5551234567",
        "lock_international": "0",
        "international_route": "1",
        "canada_routing": "2",
        "music_on_hold": "",
        "allowed_codecs": "ulaw;g722",
        "dtmf_mode": "auto",
        "nat": "yes",
        "rtp_timeout": "300",
        "rtp_hold_timeout": "600",
        # encryption off, because tools/mock_sip.py speaks plain RTP. A fixture claiming
        # encryption on would only prove the mock agrees with itself.
        "sip_traffic": "0",
        "max_expiry": "3600",
        "protocol": "1",
        "dialing_mode": "1",
    },
    {
        "id": "100002",
        "account": "100002_VoIP",
        "description": "Kitchen phone",
        "password": "mockpass2",
        "auth_type": "user",
        "device_type": "IP",
        "callerid_number": "5559876543",
        "lock_international": "0",
        "international_route": "1",
        "canada_routing": "2",
        "music_on_hold": "",
        "allowed_codecs": "ulaw",
        "dtmf_mode": "auto",
        "nat": "yes",
        "rtp_timeout": "300",
        "rtp_hold_timeout": "600",
        "sip_traffic": "0",
        "max_expiry": "3600",
        "protocol": "1",
        "dialing_mode": "1",
    },
    {
        "id": "100003",
        "account": "100003_VoIP",
        "description": "Living room phone",
        "password": "mockpass3",
        "auth_type": "user",
        "device_type": "IP",
        "callerid_number": "5550009999",
        "lock_international": "0",
        "international_route": "1",
        "canada_routing": "2",
        "music_on_hold": "",
        "allowed_codecs": "ulaw",
        "dtmf_mode": "auto",
        "nat": "yes",
        "rtp_timeout": "300",
        "rtp_hold_timeout": "600",
        "sip_traffic": "0",
        "max_expiry": "3600",
        "protocol": "1",
        "dialing_mode": "1",
    },
]

# One POP, pointing at this machine (10.0.2.2 is the emulator's alias for the host).
# The mock DIDs are all assigned POP 16, so the automatic server resolves to it. A single
# POP is deliberate: two POPs sharing one hostname cannot be told apart by the host->POP
# lookup, so a second entry would only ever resolve to the first one listed.
SERVERS = [
    {
        "server_name": "Mock POP 16",
        "server_hostname": "10.0.2.2",
        "server_pop": "16",
        "server_recommended": "yes",
    },
]

# Registration is not something the REST side can do; this is what the app is told when it
# asks. /control/register sets it so the registered state can be exercised.
REGISTRATIONS = {}

# Call records. The first pair shares a timestamp and duration because the provider records
# one leg per side of a call, which is what the app folds into a single row. The dates are
# relative to now so they fall inside the window the app asks for (yesterday..tomorrow); a
# record pinned to a fixed date reads as an empty history the moment it ages out.
def _when(days_ago, hours=9, minutes=41, seconds=12):
    d = datetime.now() - timedelta(days=days_ago)
    return d.replace(hour=hours, minute=minutes, second=seconds).strftime("%Y-%m-%d %H:%M:%S")


CALLS = [
    {
        "date": _when(0),
        "destination": "5551234567",
        "disposition": "answered",
        "description": "Outbound - Customer",
        "seconds": "42",
        "call_logs": "",
        "account": "100001_VoIP",
        "callerid": "5551234567",
    },
    {
        "date": _when(0),
        "destination": "15551110001",
        "disposition": "answered",
        "description": "Inbound - Local Caller",
        "seconds": "42",
        "call_logs": "",
        "account": "100001_VoIP",
        # A display name around the number, which the app has to reduce to digits.
        "callerid": "\"Mock Caller\" <15551110001>",
    },
    {
        "date": _when(0, hours=8, minutes=20, seconds=5),
        "destination": "5551112222",
        "disposition": "noanswer",
        "description": "Inbound - Local Caller",
        "seconds": "0",
        "call_logs": "Routing to voicemail",
        "account": "100002_VoIP",
        "callerid": "15551110002",
    },
    {
        "date": _when(1, hours=16, minutes=3, seconds=44),
        "destination": "15551110003",
        "disposition": "busy",
        "description": "Outbound - Customer",
        "seconds": "0",
        "call_logs": "Channel not available",
        "account": "100001_VoIP",
        "callerid": "5551234567",
    },
]

# Voicemail mailboxes. Two relationships matter and both are modelled here: mailbox 1001
# is shared by every DID above, and mailbox 1002 has no DID pointing at it at all, which
# is what an unmapped or freshly created box looks like. `password` is in the real
# getVoicemails payload; the app must ignore it, so the mock serves it and the parser has
# to drop it.
MAILBOXES = [
    {"mailbox": "1001", "name": "Mock main", "transcription": "yes", "password": "1234"},
    {"mailbox": "1002", "name": "Unrouted box", "transcription": "no", "password": "4321"},
]

# Exactly the fields the documented getVoicemailMessages output carries. Anything else
# kept here (a transcript, a clock time) is internal and must not leak, or the app would
# start depending on something the real API never sends.
VM_FIELDS = ("mailbox", "folder", "message_num", "date", "callerid", "duration",
             "urgent", "listened")

# The generated tone served for mp3 requests. A file rather than a base64 literal so the
# source stays readable; see audio_b64 for how it was made.
VOICEMAIL_MP3 = Path(__file__).with_name("voicemail_tone.mp3")

# Real media for the attachment tests, generated once with ffmpeg:
#   ffmpeg -f lavfi -i 'sine=frequency=660:duration=3' -ac 1 -ar 16000 -b:a 32k \
#          -y tools/mms_tone.mp3
#   ffmpeg -f lavfi -i 'testsrc=size=320x240:rate=15:duration=2' -c:v mpeg4 \
#          -b:v 200k -an -y tools/mms_clip.mp4
# Kept as files rather than encoded literals so this source stays readable, and because the
# point of each is that it is a real file the phone's own player will accept.
AUDIO_CLIP = Path(__file__).with_name("mms_tone.mp3")
VIDEO_CLIP = Path(__file__).with_name("mms_clip.mp4")
# Audio-only MP4, which is what Google Messages records a voice note as:
#   ffmpeg -f lavfi -i 'sine=frequency=520:duration=3' -c:a aac -b:a 48k -vn \
#          -y tools/mms_voice.m4a
# The -vn is the point: no video track, so the app has to read the box structure to know.
VOICE_CLIP = Path(__file__).with_name("mms_voice.m4a")
# Audio-only 3GPP, which is the container an MMS voice note arrives in:
#   ffmpeg -f lavfi -i 'sine=frequency=700:duration=3' -c:a aac -b:a 48k -vn \
#          -f 3gp -y tools/mms_voice.3gp
VOICE_3GP = Path(__file__).with_name("mms_voice.3gp")

STATE = {
    "messages": [],
    "next_id": 0,
    "voicemails": [],
    "next_vm": 0,
    "fail_code": 0,
    "fail_remaining": 0,
    # When on, every API call fails with fail_code until /control/fail or /control/reset
    # turns it off. That is what a real provider outage does (521s for hours), and it is
    # the state that must not stop the phone from registering from its saved SIP credentials.
    "fail_forever": False,
    "delay_ms": 0,
    # How many audio requests still answer `data: "false"` instead of bytes. That is what
    # a real account sends for a recording it cannot serve at that moment, and it succeeds
    # on the next request, so the app retries. Nothing else in the mock can reproduce it.
    "audio_false_remaining": 0,
    # When on, the list call drops the text of any row containing non-ASCII, which is what a
    # real account did for a message that was a single emoji while the by-id call still had
    # it. Off by default because it is a simulation of a vendor quirk, not normal behaviour.
    "strip_list_bodies": False,
    # When on, getSMS claims to know nothing and getMMS ignores its `sms` filter and answers
    # with the whole list. That combination is how one message's text ended up stored against
    # another, and it is not something the normal mock can produce by accident.
    "sms_by_id_blind": False,
    # Attachment bytes stored by sendMMS, keyed by the name the media route serves. A sent
    # picture has to be fetchable afterwards, or the app cannot show what it sent once the
    # poll replaces its local copy with the server's.
    "media_bytes": {},
}

# The vendor doc's own example shows "hello+john", which implies the API urlencodes
# message text. Whether the live API still does is unconfirmed, so this is a switch
# rather than an assumption: --encode-spaces mimics the doc, the default sends plain
# text the way a modern response reads.
ENCODE_SPACES = False


def stamp():
    return datetime.now().strftime("%Y-%m-%d %H:%M:%S")


def add_message(did, contact, text, incoming, carrier_status="Information not available",
                media=()):
    with LOCK:
        STATE["next_id"] += 1
        body = text.replace(" ", "+") if ENCODE_SPACES else text
        message = {
            "id": STATE["next_id"],
            "date": stamp(),
            "type": "1" if incoming else "0",
            "did": did,
            "contact": contact,
            "message": body,
            "carrier_status": carrier_status,
            # Names, not URLs. The absolute link is built when the row is served, because
            # only then is the request's own Host known, and 10.0.2.2 from the emulator has
            # to reach the same mock as localhost from the host.
            "media": list(media),
        }
        STATE["messages"].append(message)
        return message


def tiny_png(width=320, height=240, rgb=(70, 130, 190)):
    """A solid PNG, built here so the mock needs no image library.

    Real bytes with a real signature, because the point of the fixture is that the app has
    to identify the type from the content rather than from the URL or a header.
    """
    raw = b"".join(b"\x00" + bytes(rgb) * width for _ in range(height))

    def chunk(kind, data):
        body = kind + data
        return (struct.pack(">I", len(data)) + body +
                struct.pack(">I", zlib.crc32(body) & 0xFFFFFFFF))

    header = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) +
            chunk(b"IDAT", zlib.compress(raw, 6)) + chunk(b"IEND", b""))


def public_vm(entry):
    """The documented shape only, so the app cannot depend on mock-only fields."""
    return {field: entry[field] for field in VM_FIELDS}


def mailbox_row(mailbox):
    """A getVoicemails row, with counts computed from what is actually stored."""
    with LOCK:
        rows = [v for v in STATE["voicemails"] if v["mailbox"] == mailbox["mailbox"]]
    row = dict(mailbox)
    row["new"] = sum(1 for v in rows if v["listened"] == "no")
    row["urgent"] = sum(1 for v in rows if v["urgent"] == "yes")
    return row


def add_voicemail(mailbox, callerid, duration="00:00:05", urgent=False, listened=False,
                  transcript=None):
    with LOCK:
        STATE["next_vm"] += 1
        now = datetime.now()
        entry = {
            "mailbox": mailbox,
            "folder": "Old" if listened else ("Urgent" if urgent else "INBOX"),
            "message_num": STATE["next_vm"],
            "date": now.strftime("%Y-%m-%d"),
            "callerid": callerid,
            "duration": duration,
            "urgent": "yes" if urgent else "no",
            "listened": "yes" if listened else "no",
            # Internal. The message list carries a date only, but a transcription
            # carries a clock time, so one is kept to be able to serve that.
            "time": now.strftime("%H:%M:%S"),
            "transcript": transcript,
        }
        STATE["voicemails"].append(entry)
        return entry


def audio_b64(entry, fmt="mp3", rate=8000, cap_seconds=4):
    """The recording bytes, base64 encoded.

    mp3 unless wav is asked for, because that is what the real API does: its `format`
    parameter defaults to mp3, with wav, wav49 and gsm as the alternatives. The mp3 is a
    tone generated once with

        ffmpeg -f lavfi -i 'sine=frequency=440:duration=12' -ac 1 -ar 22050 \\
               -b:a 24k -y tools/voicemail_tone.mp3

    and kept as a file rather than a base64 literal so this source stays readable. Twelve
    seconds because the shortest seeded message is six: a fixture shorter than the
    duration the same row advertises made seek look broken when it was working, since
    there was nothing left to seek into. The seeded durations stay as they are because
    they are metadata the app displays, not a description of this file.

    The wav branch synthesises its tone, which needs no encoder.
    """
    if fmt == "mp3" and VOICEMAIL_MP3.exists():
        return base64.b64encode(VOICEMAIL_MP3.read_bytes()).decode()
    seconds = 0
    for part in entry["duration"].split(":"):
        seconds = seconds * 60 + int(part)
    seconds = max(1, min(seconds, cap_seconds))
    buf = io.BytesIO()
    with wave.open(buf, "wb") as wav:
        wav.setnchannels(1)
        wav.setsampwidth(2)
        wav.setframerate(rate)
        frames = bytearray()
        for i in range(rate * seconds):
            frames += struct.pack("<h", int(3000 * math.sin(2 * math.pi * 440 * i / rate)))
        wav.writeframes(bytes(frames))
    return base64.b64encode(buf.getvalue()).decode()


def id_base():
    """Where the next message id starts.

    Not a small constant, because the app dedupes on (did, remote_id) and a long-lived
    emulator database would silently ignore a "new" message that reused an id it already
    held. Seeding from the clock keeps restarts from colliding without anyone having to
    remember to clear the app's data before an MMS test.
    """
    return int(time.time() * 1000)


def seed():
    STATE["messages"] = []
    STATE["next_id"] = id_base()
    add_message("5551234567", "5551110001", "first of the day", incoming=True)
    add_message("5551234567", "5551110001", "second one", incoming=True)
    add_message("5551234567", "5551110001", "replied earlier", incoming=False,
                carrier_status="delivered")
    STATE["voicemails"] = []
    STATE["next_vm"] = 0
    add_voicemail("1001", "5551110002", duration="00:00:06", transcript="call me back about the invoice")
    add_voicemail("1001", "5551110003", duration="00:00:03", urgent=True)
    add_voicemail("1001", "5551110004", duration="00:00:12", listened=True)
    add_voicemail("1002", "5551110005", duration="00:00:04", transcript="wrong number, sorry")


def parse_multipart(body, boundary):
    fields = {}
    for chunk in body.split(b"--" + boundary):
        chunk = chunk.strip(b"\r\n")
        if not chunk or chunk == b"--" or b"\r\n\r\n" not in chunk:
            continue
        head, _, value = chunk.partition(b"\r\n\r\n")
        match = re.search(rb'name="([^"]+)"', head)
        if match:
            fields[match.group(1).decode()] = value.decode("utf-8", "replace")
    return fields


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        pass

    def log_api(self, note):
        clock = datetime.now().strftime("%H:%M:%S")
        print(f"{clock}  {self.command:4s} {self.path[:38]:38s} {note}", flush=True)

    def send_json(self, payload, code=200):
        body = json.dumps(payload).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def send_bytes(self, code, body, content_type="application/octet-stream"):
        self.send_response(code)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def send_raw(self, code, body, content_type="text/html"):
        raw = body.encode()
        self.send_response(code)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def params(self):
        parsed = urlparse(self.path)
        # Blank values are kept, so `text=` means an empty body rather than a missing
        # parameter. A message that arrives with no text is a case worth being able to test.
        fields = parse_qs(parsed.query, keep_blank_values=True)
        if self.command == "POST":
            length = int(self.headers.get("Content-Length") or 0)
            body = self.rfile.read(length) if length else b""
            ctype = self.headers.get("Content-Type", "")
            if "multipart/form-data" in ctype and "boundary=" in ctype:
                boundary = ctype.split("boundary=", 1)[1].strip('"').encode()
                fields = parse_multipart(body, boundary)
            elif body:
                fields = parse_qs(body.decode())
        return {k: (v[0] if isinstance(v, list) else v) for k, v in fields.items()}

    def do_GET(self):
        self.handle_any()

    def do_POST(self):
        self.handle_any()

    def handle_any(self):
        parsed = urlparse(self.path)
        if parsed.path.startswith("/control"):
            return self.control(parsed)
        if parsed.path.startswith("/media/"):
            return self.media(parsed)
        return self.api()

    def media(self, parsed):
        """An attachment link, the way `media.php?map=...` behaves.

        The name decides what is served, so a test asks for the case it wants: a real image, a
        real audio clip, a real video clip, a file that lies about being one, an expired link,
        and something too large to hold in memory.
        """
        name = parsed.path[len("/media/"):]
        with LOCK:
            stored = STATE["media_bytes"].get(name)
        if stored is not None:
            body, content_type = stored
            self.log_api(f"media {name} -> {len(body)} bytes (stored)")
            return self.send_bytes(200, body, content_type)
        self.log_api(f"media {name}")
        if name.startswith("gone"):
            return self.send_bytes(404, b"expired", "text/plain")
        if name.startswith("garbage"):
            # Declared as a JPEG, actually text. The header is the sender's word.
            return self.send_bytes(200, b"this is not an image at all." * 20, "image/jpeg")
        if name.startswith("huge"):
            # Enough to prove the cap stops it, without allocating anything clever.
            return self.send_bytes(200, b"\x00" * (24 * 1024 * 1024), "image/png")
        if name.startswith("voice3gp"):
            # Audio-only 3GPP, which is what an MMS voice note actually is.
            if VOICE_3GP.exists():
                return self.send_bytes(200, VOICE_3GP.read_bytes(), "audio/3gpp")
            return self.send_bytes(404, b"missing fixture", "text/plain")
        if name.startswith("voice"):
            if VOICE_CLIP.exists():
                return self.send_bytes(200, VOICE_CLIP.read_bytes(), "audio/mp4")
            return self.send_bytes(404, b"missing fixture", "text/plain")
        if name.startswith("audio"):
            if AUDIO_CLIP.exists():
                return self.send_bytes(200, AUDIO_CLIP.read_bytes(), "audio/mpeg")
            return self.send_bytes(404, b"missing fixture", "text/plain")
        if name.startswith("video"):
            if VIDEO_CLIP.exists():
                return self.send_bytes(200, VIDEO_CLIP.read_bytes(), "video/mp4")
            return self.send_bytes(404, b"missing fixture", "text/plain")
        return self.send_bytes(200, tiny_png(), "image/png")

    def control(self, parsed):
        fields = self.params()
        route = parsed.path.rstrip("/")
        if route == "/control/state":
            # mailbox_row takes the lock, so it is called before the lock below rather
            # than inside it: threading.Lock is not reentrant.
            mailboxes = [mailbox_row(m) for m in MAILBOXES]
            with LOCK:
                return self.send_json({
                    "dids": DIDS,
                    "messages": STATE["messages"],
                    "mailboxes": mailboxes,
                    "voicemails": STATE["voicemails"],
                    "fail_code": STATE["fail_code"],
                    "fail_remaining": STATE["fail_remaining"],
                    "fail_forever": STATE["fail_forever"],
                    "delay_ms": STATE["delay_ms"],
                })
        if route == "/control/voicemail":
            entry = add_voicemail(
                fields.get("mailbox", MAILBOXES[0]["mailbox"]),
                fields.get("callerid", "5551110009"),
                duration=fields.get("duration", "00:00:05"),
                transcript=fields.get("transcript") or None,
            )
            self.log_api(
                f"control: added voicemail {entry['mailbox']}/{entry['message_num']}"
            )
            return self.send_json({"added": public_vm(entry)})
        if route == "/control/mms":
            count = max(1, min(3, int(fields.get("count", 1))))
            kind = fields.get("kind", "image")
            message = add_message(
                fields.get("did", DIDS[0]["did"]),
                fields.get("contact", "5551110002"),
                fields.get("text", "picture from the mock"),
                incoming=True,
                media=[f"{kind}{index}.png" for index in range(1, count + 1)],
            )
            self.log_api(
                f"control: added mms id={message['id']} media={count} kind={kind}"
            )
            return self.send_json({"added": {k: v for k, v in message.items() if k != "media"},
                                   "media": message["media"]})
        if route == "/control/inbound":
            message = add_message(
                fields.get("did", DIDS[0]["did"]),
                fields.get("contact", "5551110001"),
                fields.get("text", "inbound from the mock"),
                incoming=True,
            )
            self.log_api(f"control: added inbound id={message['id']}")
            return self.send_json({"added": message})
        if route == "/control/fail":
            with LOCK:
                STATE["fail_code"] = int(fields.get("code", 522))
                # count=0 means fail forever, which is what a real outage does: the API is
                # down for hours, not for N calls. The app has to keep the phone ringing
                # from its cached SIP credentials throughout.
                STATE["fail_forever"] = int(fields.get("count", 1)) == 0
                STATE["fail_remaining"] = int(fields.get("count", 1))
            self.log_api(
                f"control: next {STATE['fail_remaining']} call(s) fail {STATE['fail_code']}"
                + (" forever" if STATE["fail_forever"] else "")
            )
            return self.send_json({
                "fail_code": STATE["fail_code"],
                "count": STATE["fail_remaining"],
                "forever": STATE["fail_forever"],
            })
        if route == "/control/delay":
            with LOCK:
                STATE["delay_ms"] = int(fields.get("ms", 0))
            self.log_api(f"control: delay {STATE['delay_ms']} ms")
            return self.send_json({"delay_ms": STATE["delay_ms"]})
        if route == "/control/audio-not-ready":
            with LOCK:
                STATE["audio_false_remaining"] = int(fields.get("count", 1))
            self.log_api(
                "control: next %d audio call(s) answer data=false"
                % STATE["audio_false_remaining"]
            )
            return self.send_json({"count": STATE["audio_false_remaining"]})
        if route == "/control/sms-by-id-blind":
            with LOCK:
                STATE["sms_by_id_blind"] = fields.get("on", "1") not in ("0", "no", "false")
            self.log_api(f"control: sms_by_id_blind={STATE['sms_by_id_blind']}")
            return self.send_json({"sms_by_id_blind": STATE["sms_by_id_blind"]})
        if route == "/control/strip-list-bodies":
            with LOCK:
                STATE["strip_list_bodies"] = fields.get("on", "1") not in ("0", "no", "false")
            self.log_api(f"control: strip_list_bodies={STATE['strip_list_bodies']}")
            return self.send_json({"strip_list_bodies": STATE["strip_list_bodies"]})
        if route == "/control/register":
            account = fields.get("account", SUBS[0]["account"])
            with LOCK:
                if fields.get("off") in ("1", "yes", "true"):
                    REGISTRATIONS.pop(account, None)
                    self.log_api(f"control: {account} unregistered")
                    return self.send_json({"registered": "no"})
                REGISTRATIONS[account] = {
                    "account": account,
                    "server_hostname": fields.get("server_hostname", "10.0.2.2"),
                    "register_transport": fields.get("transport", "TLS"),
                    "register_ip": fields.get("ip", "192.0.2.10"),
                    "register_port": fields.get("port", "5061"),
                    # Default 16: the mock DIDs are assigned POP 16, so the happy path is a
                    # match. Pass server_pop=1 to drive the mismatch warning.
                    "server_pop": fields.get("server_pop", "16"),
                }
                now = dict(REGISTRATIONS[account])
            self.log_api(f"control: {account} registered {now['register_transport']}")
            return self.send_json({"registered": "yes", "registrations": [now]})
        if route == "/control/sip-registered":
            # Called by tools/mock_sip.py when a REGISTER is granted, so the provider's
            # own getRegistrationStatus agrees with the wire instead of only with a manual
            # /control/register. The real provider learns a binding the same way.
            account = fields.get("account", "")
            with LOCK:
                REGISTRATIONS[account] = {
                    "account": account,
                    "server_hostname": fields.get("server_hostname", "10.0.2.2"),
                    "register_transport": fields.get("transport", "UDP"),
                    "register_ip": fields.get("ip", "192.0.2.10"),
                    "register_port": fields.get("port", "5060"),
                    "server_pop": fields.get("server_pop", "16"),
                }
                now = dict(REGISTRATIONS[account])
            self.log_api(f"sip: {account} registered {now['register_transport']}")
            return self.send_json({"registered": "yes", "registrations": [now]})
        if route == "/control/sip-unregistered":
            account = fields.get("account", "")
            with LOCK:
                REGISTRATIONS.pop(account, None)
            self.log_api(f"sip: {account} unregistered")
            return self.send_json({"registered": "no"})
        if route == "/control/reset":
            with LOCK:
                STATE["fail_code"] = 0
                STATE["fail_remaining"] = 0
                STATE["fail_forever"] = False
                STATE["delay_ms"] = 0
                STATE["audio_false_remaining"] = 0
                STATE["strip_list_bodies"] = False
                STATE["sms_by_id_blind"] = False
            seed()
            self.log_api("control: reset")
            return self.send_json({"reset": True})
        return self.send_json({"error": "unknown control route"}, 404)

    def api(self):
        fields = self.params()
        method = fields.get("method", "")
        if not fields.get("api_username") or not fields.get("api_password"):
            self.log_api(f"{method}: missing credentials")
            return self.send_json({"status": "invalid_credentials"})

        with LOCK:
            delay = STATE["delay_ms"]
            failing = STATE["fail_remaining"] > 0 or STATE["fail_forever"]
            if failing and STATE["fail_remaining"] > 0:
                STATE["fail_remaining"] -= 1
                code = STATE["fail_code"]
            elif failing:
                code = STATE["fail_code"]
        if delay:
            time.sleep(delay / 1000.0)
        if failing:
            self.log_api(f"{method}: forced failure {code}")
            if code == 521 or code == 522:
                return self.send_raw(code, "error code: %d" % code)
            return self.send_raw(
                500,
                '<?xml version="1.0"?><env:Envelope xmlns:env="http://www.w3.org/2003/05/soap-envelope">'
                "<env:Body><env:Fault><env:Reason><env:Text>Bad Request</env:Text></env:Reason>"
                "</env:Fault></env:Body></env:Envelope>",
                "application/soap+xml",
            )

        if method == "getDIDsInfo":
            self.log_api("dids")
            return self.send_json({"status": "success", "dids": DIDS})

        if method == "getMMS":
            did = fields.get("did", "")
            date_from = fields.get("from", "0000-00-00")
            date_to = fields.get("to", "9999-99-99")
            limit = int(fields.get("limit", 100))
            if STATE["sms_by_id_blind"] and fields.get("sms"):
                # The fallback ignoring its own filter: the whole list, newest first, which is
                # what made the first row look like the answer.
                with LOCK:
                    rows = list(STATE["messages"])
                rows.sort(key=lambda m: m["date"], reverse=True)
                self.log_api(f"getMMS sms={fields['sms']} ignored -> {len(rows)} row(s)")
                host = self.headers.get("Host", "localhost")
                return self.send_json({"status": "success", "sms": [
                    {k: v for k, v in m.items() if k != "media"} for m in rows
                ]})
            with LOCK:
                rows = [m for m in STATE["messages"]
                        if m["did"] == did and date_from <= m["date"][:10] <= date_to]
            rows.sort(key=lambda m: m["date"])
            rows = rows[-limit:]
            self.log_api(f"getMMS did={did} {date_from}..{date_to} -> {len(rows)} row(s)")
            if not rows:
                return self.send_json({"status": "no_sms"})
            # The links are absolute and point back at whichever host asked, which is how
            # the emulator's 10.0.2.2 resolves to this process rather than to nothing.
            host = self.headers.get("Host", "localhost")
            out = []
            for m in rows:
                row = {k: v for k, v in m.items() if k != "media"}
                if STATE["strip_list_bodies"] and any(ord(ch) > 127 for ch in row.get("message", "")):
                    # The vendor quirk: the row is listed, its non-ASCII characters are not.
                    # A body that was one emoji therefore arrives empty, and a body that was
                    # text plus an emoji arrives as the text alone — two different failures
                    # from the same cause, which is why the app verifies bodies by id.
                    self.log_api(f"getMMS id={row['id']} non-ASCII stripped")
                    row["message"] = "".join(
                        ch for ch in row["message"] if ord(ch) < 128
                    )
                for index, name in enumerate(m.get("media", [])[:3], start=1):
                    row[f"col_media{index}"] = f"http://{host}/media/{name}"
                out.append(row)
            return self.send_json({"status": "success", "sms": out})

        if method == "getSMS":
            wanted = fields.get("sms", "")
            if STATE["sms_by_id_blind"]:
                # Pretend not to know the id, so the caller falls through to getMMS.
                self.log_api(f"getSMS id={wanted} -> blind")
                return self.send_json({"status": "no_sms"})
            with LOCK:
                rows = [m for m in STATE["messages"] if str(m["id"]) == str(wanted)]
            self.log_api(f"getSMS id={wanted} -> {len(rows)} row(s)")
            if not rows:
                return self.send_json({"status": "no_sms"})
            return self.send_json({"status": "success", "sms": rows})

        if method == "sendSMS":
            message = add_message(fields.get("did", ""), fields.get("dst", ""),
                                  fields.get("message", ""), incoming=False)
            self.log_api(f"sendSMS did={message['did']} -> id={message['id']}")
            return self.send_json({"status": "success", "sms": message["id"]})

        if method == "sendMMS":
            # The shape the app sends: one base64 JPEG behind a data URL, and a caption in
            # `message`. The bytes are kept so the media route can serve them back, which is
            # what lets a test see the app replace its local copy with the server's.
            payload = fields.get("media2", "") or fields.get("media1", "")
            body, content_type = None, "image/jpeg"
            if payload.startswith("data:"):
                header, _, encoded = payload.partition(",")
                content_type = header[5:].split(";")[0] or "image/jpeg"
                try:
                    body = base64.b64decode(encoded)
                except Exception as error:
                    self.log_api(f"sendMMS: media2 is not base64 ({error})")
                    return self.send_json({"status": "invalid_media"})
            elif payload:
                # A URL would have to be fetched by the server. Refuse it rather than pretend,
                # because that path is documented and unused by this app.
                self.log_api("sendMMS: media1 as a URL is not supported by the mock")
                return self.send_json({"status": "invalid_media"})

            if payload and not body:
                # A data URL that decodes to nothing is a caller mistake, and storing it would
                # produce an attachment link that serves zero bytes, which looks like the
                # vendor's empty-response trap rather than like the bug it is.
                self.log_api("sendMMS: media2 decoded to no bytes")
                return self.send_json({"status": "invalid_media"})

            caption = fields.get("message", "")
            message = add_message(fields.get("did", ""), fields.get("dst", ""),
                                  caption, incoming=False)
            if body is not None:
                name = f"sent-{message['id']}"
                with LOCK:
                    STATE["media_bytes"][name] = (body, content_type)
                message["media"] = [name]
            size = len(body) if body is not None else 0
            self.log_api(
                f"sendMMS did={message['did']} -> id={message['id']}, "
                f"media {size} bytes, caption {len(caption)} chars"
            )
            return self.send_json({"status": "success", "mms": message["id"]})

        # Every voicemail call below is keyed by mailbox, not by DID. The DID-to-mailbox
        # link is the `voicemail` field that getDIDsInfo already returns.
        if method in ("getVoicemailMessages", "getVoicemailMessageFile",
                      "markListenedVoicemailMessage", "getVoicemailTranscriptions"):
            if not fields.get("mailbox"):
                self.log_api(f"{method}: missing mailbox")
                return self.send_json({"status": "missing_mailbox"})

        if method == "getVoicemails":
            wanted = fields.get("mailbox", "")
            rows = [mailbox_row(m) for m in MAILBOXES
                    if not wanted or m["mailbox"] == wanted]
            self.log_api(f"getVoicemails -> {len(rows)} mailbox(es)")
            if not rows:
                return self.send_json({"status": "no_mailbox"})
            return self.send_json({"status": "success", "voicemails": rows})

        if method == "getVoicemailFolders":
            mailbox = fields.get("mailbox", "")
            with LOCK:
                extra = {v["folder"] for v in STATE["voicemails"]
                         if v["mailbox"] == mailbox}
            # The default folders exist on an account whether or not anything is filed in
            # them, so they are always listed and anything else follows.
            names = ["INBOX", "Urgent", "Old"]
            names += sorted(extra - set(names))
            self.log_api(f"getVoicemailFolders mailbox={mailbox} -> {','.join(names)}")
            return self.send_json({
                "status": "success",
                "folders": [{"value": name, "description": name} for name in names],
            })

        if method == "getVoicemailMessages":
            mailbox = fields.get("mailbox", "")
            folder = fields.get("folder", "")
            date_from = fields.get("date_from", "0000-00-00")
            date_to = fields.get("date_to", "9999-99-99")
            with LOCK:
                rows = [v for v in STATE["voicemails"]
                        if v["mailbox"] == mailbox
                        and (not folder or v["folder"] == folder)
                        and date_from <= v["date"] <= date_to]
            rows.sort(key=lambda v: (v["date"], v["message_num"]))
            self.log_api(f"getVoicemailMessages mailbox={mailbox} folder={folder or '*'} "
                         f"{date_from}..{date_to} -> {len(rows)} row(s)")
            return self.send_json({"status": "success",
                                   "messages": [public_vm(v) for v in rows]})

        if method == "getVoicemailMessageFile":
            mailbox = fields.get("mailbox", "")
            folder = fields.get("folder", "")
            number = str(fields.get("message_num", ""))
            with LOCK:
                rows = [v for v in STATE["voicemails"]
                        if v["mailbox"] == mailbox and v["folder"] == folder
                        and str(v["message_num"]) == number]
            self.log_api(f"getVoicemailMessageFile {mailbox}/{folder}/{number} "
                         f"format={fields.get('format', 'mp3')} -> {len(rows)} row(s)")
            if not rows:
                return self.send_json({"status": "message_not_found"})
            requested = fields.get("format", "mp3")
            with LOCK:
                not_ready = STATE["audio_false_remaining"] > 0
                if not_ready:
                    STATE["audio_false_remaining"] -= 1
            if not_ready:
                # What the real account sends instead of audio, so the app's retry has
                # something to be tested against.
                self.log_api(
                    f"getVoicemailMessageFile {mailbox}/{folder}/{number} -> data=false"
                )
                return self.send_json({"status": "success", "message": {
                    "mailbox": mailbox,
                    "folder": folder,
                    "message_num": rows[0]["message_num"],
                    "data": "false",
                }})
            # An object, not an array of one. That is what the real API answers, and
            # the vendor's documentation shows the array, so a mock that follows the
            # doc hides the mismatch until a phone hits the real server. Both are
            # accepted by the app; this serves the shape the account actually returns.
            return self.send_json({"status": "success", "message": {
                "mailbox": mailbox,
                "folder": folder,
                "message_num": rows[0]["message_num"],
                "data": audio_b64(rows[0], requested),
            }})

        if method == "markListenedVoicemailMessage":
            mailbox = fields.get("mailbox", "")
            folder = fields.get("folder", "")
            number = str(fields.get("message_num", ""))
            listened = fields.get("listened", "yes")
            with LOCK:
                rows = [v for v in STATE["voicemails"]
                        if v["mailbox"] == mailbox and v["folder"] == folder
                        and str(v["message_num"]) == number]
                if rows:
                    rows[0]["listened"] = "yes" if listened == "yes" else "no"
                    # The real API moves the message between INBOX and Old as a side
                    # effect, which is exactly why (folder, message_num) cannot be the
                    # app's identity for a message.
                    rows[0]["folder"] = "Old" if listened == "yes" else "INBOX"
            self.log_api(f"markListenedVoicemailMessage {mailbox}/{number} "
                         f"listened={listened} -> "
                         f"{rows[0]['folder'] if rows else 'not found'}")
            if not rows:
                return self.send_json({"status": "message_not_found"})
            return self.send_json({"status": "success"})

        if method == "getVoicemailTranscriptions":
            mailbox = fields.get("mailbox", "")
            folder = fields.get("folder", "")
            date_from = fields.get("date_from", "0000-00-00")
            date_to = fields.get("date_to", "9999-99-99")
            with LOCK:
                rows = [v for v in STATE["voicemails"]
                        if v["mailbox"] == mailbox and v["folder"] == folder
                        and v.get("transcript")
                        and date_from <= v["date"] <= date_to]
            self.log_api(f"getVoicemailTranscriptions mailbox={mailbox} "
                         f"folder={folder} -> {len(rows)} row(s)")
            # No message_num in this payload: the real response identifies a
            # transcription by date, caller and duration only.
            return self.send_json({"status": "success", "messages": [{
                "date": f"{v['date']} {v['time']}",
                "callerid": v["callerid"],
                "duration": v["duration"],
                "folder": v["folder"],
                "result": v["transcript"],
            } for v in rows]})

        if method == "getSubAccounts":
            with LOCK:
                rows = [dict(one) for one in SUBS]
            self.log_api(f"sub-accounts -> {len(rows)}")
            return self.send_json({"status": "success", "accounts": rows})

        if method == "getServersInfo":
            self.log_api("servers")
            return self.send_json({"status": "success", "servers": SERVERS})

        if method == "getRegistrationStatus":
            account = fields.get("account", "")
            with LOCK:
                row = REGISTRATIONS.get(account)
            if not row:
                self.log_api(f"registration status {account} -> not registered")
                return self.send_json({"status": "success", "registered": "no",
                                       "registrations": []})
            self.log_api(f"registration status {account} -> {row['register_transport']}")
            return self.send_json({"status": "success", "registered": "yes",
                                   "registrations": [dict(row)]})

        if method == "setSubAccount":
            wanted = fields.get("id", "")
            with LOCK:
                target = next((one for one in SUBS if one["id"] == wanted), None)
                if target is None:
                    self.log_api(f"setSubAccount id={wanted} -> not found")
                    return self.send_json({"status": "invalid_sub_account"})
                # Only what the app is allowed to change, so a field it forgets to send
                # keeps its value here exactly as it does at the provider.
                for key in ("allowed_codecs", "sip_traffic", "max_expiry",
                            "callerid_number", "description", "canada_routing",
                            "international_route", "dtmf_mode"):
                    if key in fields:
                        target[key] = fields[key]
                kept = dict(target)
            self.log_api(f"setSubAccount {kept['account']} codecs={kept['allowed_codecs']} "
                         f"encrypted={kept['sip_traffic']} expiry={kept['max_expiry']}")
            return self.send_json({"status": "success"})

        if method == "setDIDPOP":
            did = fields.get("did", "")
            pop = fields.get("pop", "")
            with LOCK:
                target = next((one for one in DIDS if one["did"] == did), None)
                if target is None:
                    self.log_api(f"setDIDPOP did={did} -> not found")
                    return self.send_json({"status": "invalid_did"})
                target["pop"] = pop
            self.log_api(f"setDIDPOP {did} pop={pop}")
            return self.send_json({"status": "success"})

        if method == "setDIDRouting":
            did = fields.get("did", "")
            routing = fields.get("routing", "")
            with LOCK:
                target = next((one for one in DIDS if one["did"] == did), None)
                if target is None:
                    self.log_api(f"setDIDRouting did={did} -> not found")
                    return self.send_json({"status": "invalid_did"})
                target["routing"] = routing
            self.log_api(f"setDIDRouting {did} routing={routing}")
            return self.send_json({"status": "success"})

        if method == "getCDR":
            date_from = fields.get("date_from", "0000-00-00")
            date_to = fields.get("date_to", "9999-99-99")
            account = fields.get("account", "")
            wanted = [name for name in ("answered", "noanswer", "busy", "failed")
                      if fields.get(name) in ("1", "yes", "true")]
            rows = [one for one in CALLS if date_from <= one["date"][:10] <= date_to]
            if account:
                rows = [one for one in rows if one.get("account") == account]
            if wanted:
                rows = [one for one in rows if one.get("disposition") in wanted]
            self.log_api(f"getCDR {date_from}..{date_to} account={account or 'any'} "
                         f"-> {len(rows)} row(s)")
            return self.send_json({"status": "success", "cdr": rows})

        self.log_api(f"{method}: unknown method")
        return self.send_json({"status": "invalid_method"})


def main():
    global ENCODE_SPACES
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--delay-ms", type=int, default=0)
    parser.add_argument("--encode-spaces", action="store_true",
                        help="send message bodies with + for spaces, as the vendor doc example shows")
    args = parser.parse_args()
    STATE["delay_ms"] = args.delay_ms
    ENCODE_SPACES = args.encode_spaces
    seed()
    print(f"mock VoIP.ms on http://0.0.0.0:{args.port}/rest.php", flush=True)
    print(f"  {len(STATE['messages'])} seeded message(s), control at /control/state", flush=True)
    print(f"  spaces encoded as +: {ENCODE_SPACES}", flush=True)
    ThreadingHTTPServer(("0.0.0.0", args.port), Handler).serve_forever()


if __name__ == "__main__":
    main()
