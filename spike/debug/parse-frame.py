data = bytes.fromhex(open("/Users/dku/Documents/ndn-clojure/spike/debug/frame.hex").read().strip())
print("total:", len(data))

def rv(d, o):
    b = d[o]; o += 1
    if b == 0xFD:
        return int.from_bytes(d[o:o+2], "big"), o + 2
    if b == 0xFE:
        return int.from_bytes(d[o:o+4], "big"), o + 4
    if b == 0xFF:
        return int.from_bytes(d[o:o+8], "big"), o + 8
    return b, o

def walk(d, off, end, depth=0):
    while off < end:
        t, off = rv(d, off)
        l, off = rv(d, off)
        v = d[off:off+l]
        off += l
        desc = ""
        if t == 7:
            parts = []
            o2 = 0
            while o2 < l:
                ct, o2 = rv(v, o2)
                cl, o2 = rv(v, o2)
                parts.append(v[o2:o2+cl].decode("utf-8", "replace"))
                o2 += cl
            desc = " Name(" + "/".join(parts) + ")"
        print("  "*depth + f"type={t} len={l}{desc}")
        if t in (6, 7, 20, 22, 100, 80):
            walk(v, 0, l, depth+1)

walk(data, 0, len(data))
