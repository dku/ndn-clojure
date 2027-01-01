import { Interest, Name } from "@ndn/packet";
import { Encoder } from "@ndn/tlv";
import WebSocket from "ws";
import { writeFileSync } from "node:fs";

const interest = new Interest(new Name("/spike/clj"), Interest.CanBePrefix);
const wire = Encoder.encode(interest);
const sock = new WebSocket("ws://127.0.0.1:19696");
sock.binaryType = "arraybuffer";
sock.on("message", (data) => {
  const hex = Buffer.from(data).toString("hex");
  console.log("MSG", hex.length / 2, "bytes");
  writeFileSync("/Users/dku/Documents/ndn-clojure/spike/debug/frame.hex", hex);
  sock.close();
});
sock.on("open", () => sock.send(wire));
sock.on("close", () => console.log("CLOSE"));
sock.on("error", (e) => console.log("ERR", e.message));
setTimeout(() => { sock.close(); }, 8000);
