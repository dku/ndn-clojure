import { Interest, Name } from "@ndn/packet";
import { Encoder } from "@ndn/tlv";
import WebSocket from "ws";

const interest = new Interest(new Name("/spike/clj"), Interest.CanBePrefix);
const wire = Encoder.encode(interest);
console.log("sending", wire.length, "bytes:", Buffer.from(wire).toString("hex"));

const sock = new WebSocket("ws://127.0.0.1:19696");
sock.binaryType = "arraybuffer";
sock.on("message", (data) => {
  const buf = Buffer.from(data);
  console.log("MSG", buf.length, "bytes:", buf.toString("hex").slice(0, 120));
});
sock.on("open", () => {
  console.log("OPEN");
  sock.send(wire);
  setTimeout(() => sock.close(), 6000);
});
sock.on("close", () => console.log("CLOSE"));
sock.on("error", (e) => console.log("ERR", e.message));
