def read_varint(data, off):
    v = 0
    while True:
        b = data[off]; off += 1
        v = (v << 7) | (b & 0x7F)
        if not (b & 0x80):
            return v, off

def walk(data, off, end, depth=0):
    while off < end:
        t, off = read_varint(data, off)
        l, off = read_varint(data, off)
        v = data[off:off + l]
        off += l
        desc = ""
        if t == 7:
            parts = []
            o2 = 0
            while o2 < l:
                ct, o2 = read_varint(v, o2)
                cl, o2 = read_varint(v, o2)
                parts.append(v[o2:o2 + cl].decode("utf-8", "replace"))
                o2 += cl
            desc = " Name(" + "/".join(parts) + ")"
        elif t == 8:
            desc = " '" + v.decode("utf-8", "replace") + "'"
        elif t == 21:
            desc = " Content(" + str(l) + "B)"
        elif t == 25:
            desc = " Freshness=" + str(int.from_bytes(v, "big"))
        print("  " * depth + f"type={t} len={l}{desc}")
        if t in (6, 7, 20, 22):
            walk(v, 0, l, depth + 1)

line = [l for l in open("/Users/dku/Documents/ndn-clojure/spike/producer.log") if l.startswith("data-hex")][-1]
data = bytes(int(h, 16) for h in line.split()[1:])
print("bytes:", len(data))
walk(data, 0, len(data))
