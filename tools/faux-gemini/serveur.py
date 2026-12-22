#!/usr/bin/env python3
"""Faux serveur Gemini (bibliothèque standard seule) pour rejouer le vrai parcours de l'app sans clé.

    python3 tools/faux-gemini/serveur.py            # port 8787
    ./gradlew assembleDebug -PgeminiBase=http://10.0.2.2:8787

Scénario : un brouillon avec un nom mal écrit et une date incohérente, une retouche à la voix, puis « c'est bon ».
Pannes : curl 'localhost:8787/panne?refuse_reglages=1' (1007 au premier essai),
         'coupe_apres_brouillon=1' (coupure pendant la lecture), 'relecture=lente|echec', 'direct=0' (secours REST),
         'accord_malgre_doute=1' (« c'est bon » alors qu'une date est fausse : l'app doit faire reposer la question),
         'annule=1' (Gemini retire son brouillon pendant la vérification), 'secours=429' (secours REST refusé),
         'accord_trop_tot=1' (« c'est bon » pendant la vérification de la retouche : l'app doit refuser).
Journal de ce que l'app envoie : curl localhost:8787/journal
"""
import base64
import hashlib
import json
import math
import struct
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qsl, urlparse

FAULTS = {}
LOG = []
DRAFT = ("Bonjour Madame Rochat,\n\nMerci pour votre message. Je passerai mardi 14 janvier à 9h00 à l'immeuble "
         "Henri Moussart pour regarder la fuite.\n\nCordialement,\nCarlos")
CHANGED = DRAFT.replace("mardi 14 janvier à 9h00", "jeudi 14 janvier à 10h00").replace("Henri Moussart", "Henry-Moussard")


def log(kind, **data):
    LOG.append({"t": round(time.time(), 1), "quoi": kind, **data})
    print(json.dumps(LOG[-1], ensure_ascii=False), flush=True)


def tone(seconds=0.8, hz=330):
    """Un son doux à la place de la voix : prouve que l'audio sort sans rien imiter."""
    count = int(24000 * seconds)
    pcm = b"".join(struct.pack("<h", int(2500 * math.sin(2 * math.pi * hz * i / 24000))) for i in range(count))
    return base64.b64encode(pcm).decode()


class Conversation:
    """Une connexion Live. Le micro de l'émulateur est muet : le temps d'écoute fait avancer le scénario."""

    def __init__(self, handler):
        self.handler = handler
        self.lock = threading.Lock()
        self.step = "demande"
        self.listening_since = None
        self.calls = 0
        self.waiting_tool = False

    def send(self, payload):
        data = json.dumps(payload, ensure_ascii=False).encode()
        size = len(data)
        head = bytes([0x81]) + (bytes([size]) if size < 126 else
                                b"\x7e" + struct.pack(">H", size) if size < 65536 else b"\x7f" + struct.pack(">Q", size))
        with self.lock:
            self.handler.wfile.write(head + data)
            self.handler.wfile.flush()

    def close(self, code, reason):
        body = struct.pack(">H", code) + reason.encode()
        with self.lock:
            self.handler.wfile.write(bytes([0x88, len(body)]) + body)
            self.handler.wfile.flush()

    def receive(self):
        read = self.handler.rfile.read
        message = b""
        while True:
            head = read(2)
            if len(head) < 2:
                return None
            size = head[1] & 0x7F
            if size == 126:
                size = struct.unpack(">H", read(2))[0]
            elif size == 127:
                size = struct.unpack(">Q", read(8))[0]
            mask = read(4)
            raw = read(size)
            data = bytes(b ^ mask[i % 4] for i, b in enumerate(raw)) if size < 2000 else self.unmask(raw, mask)
            opcode = head[0] & 0x0F
            if opcode == 8:
                return None
            if opcode == 9:
                with self.lock:
                    self.handler.wfile.write(bytes([0x8A, len(data)]) + data)
                continue
            if opcode in (0, 1, 2):
                message += data
                if head[0] & 0x80:
                    return json.loads(message)

    @staticmethod
    def unmask(raw, mask):
        key = int.from_bytes((mask * (len(raw) // 4 + 1))[:len(raw)], "big")
        return (int.from_bytes(raw, "big") ^ key).to_bytes(len(raw), "big")

    def heard(self, text):
        self.send({"serverContent": {"inputTranscription": {"text": text}}})

    def say(self, text):
        self.send({"serverContent": {"outputTranscription": {"text": text}}})
        self.send({"serverContent": {"modelTurn": {"parts": [
            {"inlineData": {"mimeType": "audio/pcm;rate=24000", "data": tone()}}]}}})

    def call(self, name, args):
        self.calls += 1
        self.waiting_tool = True
        log("outil_demande", nom=name)
        self.send({"toolCall": {"functionCalls": [{"id": f"c{self.calls}", "name": name, "args": args}]}})
        self.send({"serverContent": {"turnComplete": True}})

    def advance(self):
        self.listening_since = None
        log("etape", nom=self.step)
        if self.step == "demande":
            self.step = "retouche"
            self.heard("Réponds-lui que je passe mardi 14 janvier à 9 heures à l'immeuble Henri Moussart")
            self.say("D'accord, attends, je te fais ça.")
            time.sleep(1.2)
            self.call("propose_draft", {"body": DRAFT, "language": "fr"})
            if FAULTS.pop("annule", None):
                time.sleep(0.5)
                self.send({"toolCallCancellation": {"ids": [f"c{self.calls}"]}})
                self.waiting_tool = False
                self.step = "demande"
        elif self.step == "retouche" and FAULTS.pop("accord_malgre_doute", None):
            self.heard("C'est bon")
            time.sleep(0.6)
            self.call("finish_draft", {})
        elif self.step == "retouche":
            self.step = "accord"
            self.heard("Non, mets jeudi 14 à 10 heures")
            time.sleep(1)
            self.call("propose_draft", {"body": CHANGED, "language": "fr"})
        elif self.step == "accord":
            self.step = "fini"
            self.heard("C'est bon")
            time.sleep(0.6)
            self.call("finish_draft", {})
        elif self.step == "prenom":
            self.step = "adieu"
            self.heard("Je m'appelle Carlos, signe Carlos")
            time.sleep(0.8)
            self.call("save_profile", {"first_name": "Carlos", "signature": "Cordialement,\nCarlos"})

    def run(self):
        setup = (self.receive() or {}).get("setup", {})
        resumed = setup.get("sessionResumption", {}).get("handle")
        tuned = "realtimeInputConfig" in setup
        prompt = json.dumps(setup.get("systemInstruction", {}), ensure_ascii=False)
        log("connexion", modele=setup.get("model"), reglages=tuned, reprise=resumed,
            date_donnee="Nous sommes le" in prompt)
        if tuned and FAULTS.pop("refuse_reglages", None):
            return self.close(1007, "Request contains an invalid argument.")
        self.send({"setupComplete": {}})
        self.send({"sessionResumptionUpdate": {"newHandle": "reprise-1", "resumable": True}})
        if resumed or "déjà affiché devant lui" in prompt:
            self.step = "retouche"
        while True:
            message = self.receive()
            if message is None:
                return log("deconnexion")
            if "realtimeInput" in message:
                if message["realtimeInput"].get("audioStreamEnd"):
                    log("micro_en_pause")
                    self.listening_since = None
                elif self.listening_since is None:
                    self.listening_since = time.time()
                elif self.waiting_tool and not (self.step == "accord" and "accord_trop_tot" in FAULTS):
                    self.listening_since = time.time()
                elif time.time() - self.listening_since > 4 and self.step not in ("fini", "adieu"):
                    self.advance()
            elif "clientContent" in message:
                text = message["clientContent"]["turns"][0]["parts"][0]["text"]
                log("consigne", texte=text[:90])
                if "toute première conversation" in text:
                    self.step = "prenom"
                    self.say("Bonjour ! Je suis ton assistant. Comment tu t'appelles, et comment tu signes tes e-mails ?")
                else:
                    self.say("Madame Rochat demande si tu peux passer pour une fuite. Qu'est-ce que tu veux lui répondre ?")
                self.send({"serverContent": {"turnComplete": True}})
                self.listening_since = None
            elif "toolResponse" in message:
                answer = message["toolResponse"]["functionResponses"][0]
                log("outil_repondu", nom=answer["name"], reponse=answer["response"])
                self.waiting_tool = False
                if answer["response"].get("status") == "doubt_pending":
                    self.say("Le 14, c'est un jeudi. Tu veux mardi 12 ou jeudi 14 ?")
                    self.send({"serverContent": {"turnComplete": True}})
                    self.step = "retouche"
                    self.listening_since = None
                if answer["response"].get("status") == "too_early":
                    FAULTS.pop("accord_trop_tot", None)
                    self.step = "accord"
                if answer["name"] == "save_profile":
                    self.say("Enchanté Carlos ! Tu veux me donner ton adresse ou ton téléphone ?")
                    self.send({"serverContent": {"turnComplete": True}})
                if answer["name"] == "propose_draft" and FAULTS.pop("coupe_apres_brouillon", None):
                    time.sleep(1)
                    return self.close(1011, "Internal error")


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *args):
        pass

    def reply(self, payload, code=200):
        data = json.dumps(payload, ensure_ascii=False).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        url = urlparse(self.path)
        if self.headers.get("Upgrade", "").lower() == "websocket":
            if FAULTS.get("direct") == "0":
                return self.reply({"error": {"message": "indisponible"}}, 503)
            key = self.headers["Sec-WebSocket-Key"] + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
            self.send_response(101)
            self.send_header("Upgrade", "websocket")
            self.send_header("Connection", "Upgrade")
            self.send_header("Sec-WebSocket-Accept", base64.b64encode(hashlib.sha1(key.encode()).digest()).decode())
            self.end_headers()
            try:
                Conversation(self).run()
            except (BrokenPipeError, ConnectionResetError):
                log("deconnexion_brutale")
            self.close_connection = True
        elif url.path == "/panne":
            FAULTS.clear()
            FAULTS.update(parse_qsl(url.query))
            self.reply(FAULTS)
        elif url.path == "/journal":
            self.reply(LOG)
        elif url.path == "/v1beta/models":
            self.reply({"models": [
                {"name": "models/gemini-live-1", "supportedGenerationMethods": ["bidiGenerateContent"]},
                {"name": "models/gemini-3.8-flash", "supportedGenerationMethods": ["generateContent"]}]})
        else:
            self.reply({"error": {"message": "inconnu"}}, 404)

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))) or b"{}")
        system = json.dumps(body.get("systemInstruction", {}), ensure_ascii=False)
        contents = body.get("contents", [])
        extra = {}
        if "relecteur" in system:
            log("relecture_demandee")
            if FAULTS.get("relecture") == "echec":
                return self.reply({"error": {"message": "surcharge"}}, 503)
            time.sleep(12 if FAULTS.get("relecture") == "lente" else 2)
            asked = json.dumps(contents, ensure_ascii=False)
            facts = [{"texte": "Henri Moussart", "statut": "corrige", "correction": "Henry-Moussard",
                      "detail": "immeuble trouvé à Genève"}] if "Henri Moussart" in asked.split("MESSAGE À VÉRIFIER")[-1] \
                else [{"texte": "Henry-Moussard", "statut": "ok", "detail": "immeuble trouvé à Genève"}]
            parts = [{"text": json.dumps({"faits": facts}, ensure_ascii=False)}]
            extra = {"groundingMetadata": {"webSearchQueries": ["immeuble Henry-Moussard"],
                                           "groundingChunks": [{"web": {"uri": "https://exemple.ch", "title": "x"}}]}}
        elif any("propose_draft" in json.dumps(tool) for tool in body.get("tools", [])):
            log("secours_rest", tours=len(contents), outils=list(body.get("toolConfig", {})))
            if FAULTS.get("secours") == "429":
                return self.reply({"error": {"message": "quota"}}, 429)
            if FAULTS.get("refuse_melange") and body.get("toolConfig"):
                return self.reply({"error": {"message": "Unknown name includeServerSideToolInvocations"}}, 400)
            parts = [{"functionCall": {"name": "propose_draft", "args": {"body": DRAFT, "language": "fr"}}}]
        else:
            log("express_ou_retouche")
            time.sleep(1)
            parts = [{"text": "Salut Paulo, j'arrive avec un quart d'heure de retard. À tout de suite !"}]
        self.reply({"candidates": [{"content": {"role": "model", "parts": parts}, "finishReason": "STOP", **extra}]})


if __name__ == "__main__":
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 8787
    print(f"Faux Gemini sur http://127.0.0.1:{port}", flush=True)
    ThreadingHTTPServer(("127.0.0.1", port), Handler).serve_forever()
