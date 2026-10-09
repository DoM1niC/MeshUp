# Unabhängiger Kodierer nach den Regeln von kotlinx-serialization-cbor (Codec.cbor in Payload.kt):
# Klassen = Map unbestimmter Länge (0xBF … 0xFF), Felder in Deklarationsreihenfolge, Standardwerte fehlen,
# Listen unbestimmter Länge (0x9F … 0xFF), Ganzzahlen so kurz wie möglich.
import json, struct, sys

def head(major, n):
    if n < 24: return bytes([major << 5 | n])
    if n < 0x100: return bytes([major << 5 | 24, n])
    if n < 0x10000: return bytes([major << 5 | 25]) + struct.pack('>H', n)
    if n < 0x100000000: return bytes([major << 5 | 26]) + struct.pack('>I', n)
    return bytes([major << 5 | 27]) + struct.pack('>Q', n)

def enc(v, t):
    if t == 'string':
        b = v.encode('utf-8'); return head(3, len(b)) + b
    if t in ('int', 'long'):
        return head(0, v) if v >= 0 else head(1, -1 - v)
    if t == 'bool':
        return b'\xf5' if v else b'\xf4'
    if t.startswith('list:'):
        return b'\x9f' + b''.join(enc(x, t[5:]) for x in v) + b'\xff'
    return cls(SCHEMAS[t], v)

REQ = object()
SCHEMAS = {
  'CallSignal': [('callId','string',REQ),('type','int',REQ),('reason','int',0),('video','bool',False),('groupId','string',None),
                 ('members','list:string',None),('invited','list:string',None),('camera','bool',False),('again','bool',False),
                 ('net','NetCallRef',None)],
  'NetCallRef': [('chatId','string',REQ),('callId','string',None),('login','string',None),('sender','string',None),('name','string',None),
                 ('network','string',None),('error','string',None),('where','string',None),('group','bool',False)],
  'NetCall': [('id','string',REQ),('state','string',REQ),('video','bool',False),('group','bool',False),('startedAt','long',0),
              ('durationMs','long',0),('elsewhere','bool',False),('here','bool',False)],
}

def cls(schema, obj):
    out = b'\xbf'
    for name, t, d in schema:
        if name not in obj:
            assert d is not REQ, name
            continue
        v = obj[name]
        # Standardwert fehlt (eine leere Liste ist nicht null und wird geschrieben).
        if d is not REQ and not isinstance(v, list) and v == d: continue
        out += enc(name, 'string') + enc(v, t)
    return out + b'\xff'

CHAT = '!9BGcOc0OXeaev9XHH6v4rg:bridge.meshup.invalid'
WA = '4F2A9C61E07B3D58A1C9E2F4B6D80A13'
CID = '0b5c3e8e-6a4f-4d2b-9f5e-3c1a7d9e2b10'
GHOST = '@whatsapp_lid-227100908883975:bridge.meshup.invalid'
A = 'a' * 64
B = 'b' * 64
vectors = [
  ('offer-in', 'CallSignal', {'callId': CID, 'type': 1, 'net': {'chatId': CHAT, 'callId': WA, 'login': '4935017672414', 'sender': GHOST, 'name': 'Dominic', 'network': 'whatsapp'}}),
  ('offer-out', 'CallSignal', {'callId': CID, 'type': 1, 'net': {'chatId': CHAT, 'login': '4935017672414', 'network': 'whatsapp'}}),
  ('offer-video', 'CallSignal', {'callId': CID, 'type': 1, 'video': True, 'net': {'chatId': CHAT}}),
  ('ringing-net', 'CallSignal', {'callId': CID, 'type': 2, 'net': {'chatId': CHAT, 'callId': WA}}),
  ('accept', 'CallSignal', {'callId': CID, 'type': 3}),
  ('reject-busy', 'CallSignal', {'callId': CID, 'type': 4, 'reason': 1}),
  ('reject-net-unavailable', 'CallSignal', {'callId': CID, 'type': 4, 'reason': 5}),
  ('end-elsewhere-phone', 'CallSignal', {'callId': CID, 'type': 5, 'reason': 2, 'net': {'chatId': CHAT, 'callId': WA, 'where': 'phone'}}),
  ('end-net-failed', 'CallSignal', {'callId': CID, 'type': 5, 'reason': 4, 'net': {'chatId': CHAT, 'error': 'privacy'}}),
  ('end-no-answer', 'CallSignal', {'callId': CID, 'type': 5, 'reason': 6, 'net': {'chatId': CHAT, 'callId': WA}}),
  ('resume-connected', 'CallSignal', {'callId': CID, 'type': 10, 'reason': 1, 'net': {'chatId': CHAT, 'callId': WA, 'login': '4935017672414', 'network': 'whatsapp'}}),
  ('invite-group', 'CallSignal', {'callId': CID, 'type': 11, 'groupId': 'g-1', 'members': [A, B], 'invited': [], 'camera': True, 'again': True}),
  ('net-call-here', 'NetCall', {'id': WA, 'state': 'ended', 'startedAt': 1791200000000, 'durationMs': 151000, 'here': True}),
]
out = {
  'comment': 'CallSignal (Frame CALL_SIGNAL 0x40) samt NetCallRef und NetCall.here - Kodierung wie kotlinx (Codec.cbor in Payload.kt): '
             'Map unbestimmter Länge, Felder in Deklarationsreihenfolge, Standardwerte fehlen. Von Hand nach diesen Regeln erzeugt '
             '(unabhängig vom JavaScript-Code, relay/test/vectors/call-signal.py); App (GatewayVectorsTest) und Bridge (pkg/meshcall) '
             'sollen dieselben Bytes liefern bzw. lesen. Die Bridge kodiert kerndeterministisch (bestimmte Länge) - das liest die App '
             'ebenso; dort zählen die dekodierten Felder.',
  'vectors': [{'name': n, 'class': c, 'hex': cls(SCHEMAS[c], o).hex(), 'json': o} for n, c, o in vectors],
}
json.dump(out, sys.stdout, indent=1, ensure_ascii=False)
print()
