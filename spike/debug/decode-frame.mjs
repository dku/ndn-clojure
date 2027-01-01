import { LpService } from "@ndn/lp";
import { Decoder } from "@ndn/tlv";
import { readFileSync } from "node:fs";
const hex = readFileSync("/Users/dku/Documents/ndn-clojure/spike/debug/frame.hex", "utf8").trim();
const bytes = Uint8Array.from(hex.match(/../g).map((h) => parseInt(h, 16)));
const svc = new LpService({}, null);
for await (const pkt of svc.rx([new Decoder(bytes).read()])) {
  if (pkt instanceof LpService.RxError) {
    console.log("RxError:", pkt.cause?.message ?? pkt.message ?? Object.keys(pkt));
    console.log("cause stack:", pkt.cause?.stack?.split("\n").slice(0, 6).join("\n"));
  } else {
    console.log("decoded:", pkt.l3?.constructor?.name, pkt.l3?.name?.toString());
  }
}
