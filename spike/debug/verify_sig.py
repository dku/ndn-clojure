import hashlib

line = [l for l in open("/Users/dku/Documents/ndn-clojure/spike/producer.log") if l.startswith("data-hex")][-1]
data = bytes(int(h, 16) for h in line.split()[1:])
print("len:", len(data))


def read_varint(data, off):
    b = data[off]; off += 1
    if b == 0xFD:
        v = int.from_bytes(data[off:off + 2], "big"); off += 2
    elif b == 0xFE:
        v = int.from_bytes(data[off:off + 4], "big"); off += 4
    elif b == 0xFF:
        v = int.from_bytes(data[off:off + 8], "big"); off += 8
    else:
        v = b
    return v, off


off = 0
t, off = read_varint(data, off)
l, off = read_varint(data, off)
end = off + l
print("outer type", t, "len", l, "total", end, "actual", len(data))

sig_info = None
sig_value = None
while off < end:
    t, off = read_varint(data, off)
    l, off = read_varint(data, off)
    v = data[off:off + l]
    off += l
    print("field", t, "len", l)
    if t == 22:
        sig_info = v
    if t == 23:
        sig_value = v

sig_info_offset = data.index(b"\x16\x03")
signed = data[2:sig_info_offset]
print("signed len:", len(signed))
print("computed:", hashlib.sha256(signed).hexdigest())
print("in packet:", sig_value.hex())
print("match:", hashlib.sha256(signed).digest() == sig_value)
