import { Data } from "@ndn/packet";
import { Decoder } from "@ndn/tlv";
import { readFileSync } from "node:fs";
const hex = readFileSync("/Users/dku/Documents/ndn-clojure/spike/debug/frame.hex", "utf8").trim();
const frame = Uint8Array.from(hex.match(/../g).map((h) => parseInt(h, 16)));
// strip LpPacket(2+2) + Fragment header (2): inner Data starts at offset 6
const inner = frame.slice(4);
try {
  const data = Data.decodeFrom(new Decoder(inner));
  console.log("decoded:", data.name.toString());
} catch (e) {
  console.log("ERR:", e.message);
  console.log(e.stack.split("\n").slice(0, 8).join("\n"));
}
