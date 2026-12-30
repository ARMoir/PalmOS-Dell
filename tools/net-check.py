#!/usr/bin/env python3
"""Build a standalone 68K NetLib probe without a Palm SDK or cross compiler."""
import argparse
import re
import struct
from pathlib import Path

parser = argparse.ArgumentParser()
parser.add_argument('output', type=Path)
parser.add_argument('--host', default='example.com')
parser.add_argument('--port', default=80, type=int)
args = parser.parse_args()
if not re.fullmatch(r'[a-zA-Z0-9.-]{1,63}', args.host) or not 1 <= args.port <= 65535:
    parser.error('Expected a hostname and TCP port')
query = f'HEAD / HTTP/1.0\r\nHost: {args.host}\r\nConnection: close\r\n\r\n'.encode()
code = bytearray()
labels = {}
fixups = []

def emit(*words):
    for n in words:
        code.extend(struct.pack('>H', n & 65535))

def label(key):
    labels[key] = len(code)

def relative(op, key):
    emit(op)
    fixups.append((len(code), key))
    emit(0)

def trap(num, count):
    emit(0x4e4f, num, 0x4fef, count)  # trap #15, selector, pop arguments

def pea(offset):
    emit(0x486e, offset)

def word(value):
    emit(0x3f3c, value)

def net(selector, count):
    emit(0x3f2e, -14)  # library reference
    trap(0xa800+selector, count)

def timeout():
    pea(-16)  # Err*
    emit(0x2f3c, 0, 300)

def failed(key):
    emit(0x4a40)  # tst.w d0
    relative(0x6600, key)

# Stack-local state only. A6-640 holds a 568-byte NetHostInfoBufType,
# reused for the HTTP response after copying the destination address.
emit(0x4e56, -640)
pea(-4)
pea(-8)
pea(-12)
trap(0xa08f, 12)  # SysAppStartup
failed('return')
emit(0x206e,-12,0x4a50)  # normal launch only
relative(0x6600,'exit')
pea(-14)
relative(0x487a, 'lib')
trap(0xa0ba, 8)
failed('noLib')
pea(-16)
net(1,6)
emit(0x0c40,0x1201)
relative(0x6700,'dns')
failed('noNet')
label('dns')
timeout()
pea(-640)
relative(0x487a,'host')
net(27,18)
emit(0x2008)  # move.l a0,d0
relative(0x6700,'noDns')
emit(0x2068,12,0x2050)  # hostInfo.addrListP[0]
emit(0x2d50,-44,0x2d7c,2,args.port,-48)  # sockaddr_in
timeout()
word(0)
word(0x01ff)  # byte enums with deliberately nonzero padding
word(0x02ff)
net(7,16)
emit(0x3d40,-18)
relative(0x6b00,'noSocket')
timeout()
word(8)
pea(-48)
emit(0x3f2e,-18)
net(12,18)
failed('noConnect')
timeout()
word(0)
emit(0x42a7)
word(0)
word(len(query))
relative(0x487a,'query')
emit(0x3f2e,-18)
net(17,26)
emit(0x0c40,len(query))
relative(0x6600,'noSend')
timeout()
emit(0x42a7,0x42a7)
word(0)
word(256)
pea(-640)
emit(0x3f2e,-18)
net(19,28)
emit(0x0c40,5)
relative(0x6d00,'noReply')  # blt
emit(0x0cae,0x4854,0x5450,-640,0x660a,0x0c2e,0x002f,-636)
relative(0x6700,'success')
alerts = {
    'noReply':'No HTTP response.',
    'noSend':'HTTP request failed.',
    'noConnect':'TCP connection failed.',
    'success':'Received an HTTP response through Palm NetLib.',
    'noSocket':'Could not open a TCP socket.',
    'noDns':'Name lookup failed.',
    'noNet':'Network unavailable. Enable guest networking and reopen Net Check.',
    'noLib':'Net.lib unavailable.'
}
for i, key in enumerate(alerts):
    label(key)
    word(1000+i)
    trap(0xa192,2)  # FrmAlert
    relative(0x6000,'closeSocket' if i<4 else 'closeLib' if i<6 else 'exit')
label('closeSocket')
timeout()
emit(0x3f2e,-18)
net(8,12)
label('closeLib')
word(1)
net(2,4)
label('exit')
for offset in (-4,-8,-12):
    emit(0x2f2e,offset)
trap(0xa090,12)
label('return')
emit(0x7000,0x4e5e,0x4e75)
for key, value in [('lib',b'Net.lib'),('host',args.host.encode()),('query',query)]:
    label(key)
    code.extend(value+b'\0')
    if len(code)%2:
        code.append(0)
for index, key in fixups:
    struct.pack_into('>h',code,index,labels[key]-index)
resources = [
    (b'code',0,struct.pack('>IIIIHHHH',40,0,8,32,0,0x3f3c,1,0xa9f0)),
    (b'code',1,code),
    (b'tver',1,b'1.0\0')
]
for i, message in enumerate(alerts.values()):
    text = f'Net Check\0{args.host}:{args.port}\n{message}\0OK\0'.encode()
    resources.append((b'Talt',1000+i,struct.pack('>4H',1,0,1,0)+text))
header = struct.pack('>32sHH24x4s4s8xH',b'Net Check',1,1,b'appl',b'ANcK',len(resources))
body = bytearray()
table = bytearray()
for typ, ident, data in resources:
    table.extend(struct.pack('>4sHI',typ,ident,80+10*len(resources)+len(body)))
    body.extend(data)
    if len(body)%2:
        body.append(0)
args.output.write_bytes(header+table+b'\0\0'+body)
