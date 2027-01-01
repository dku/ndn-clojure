import { Forwarder } from "@ndn/fw";
import { WsTransport } from "@ndn/ws-transport";
import { consume } from "@ndn/endpoint";
import { Interest, Name } from "@ndn/packet";

const fw = Forwarder.getDefault();
fw.addEventListener("pktrx", (evt) => {
  const p = evt.packet;
  const l3 = p?.l3;
  const kind = l3?.constructor?.name;
  console.log("PKTRX", kind, l3?.name?.toString() ?? "", "token:", JSON.stringify(p?.token ?? null));
});
fw.addEventListener("pkttx", (evt) => {
  const p = evt.packet;
  const l3 = p?.l3;
  const kind = l3?.constructor?.name;
  console.log("PKTTX", kind, l3?.name?.toString() ?? "", "token:", JSON.stringify(p?.token ?? null));
});

const face = await WsTransport.createFace({}, "ws://127.0.0.1:19696");
face.addEventListener("rxerror", (evt) => {
  console.log("RXERROR:", evt.detail?.message ?? evt.detail);
});
face.addEventListener("down", (evt) => {
  console.log("FACEDOWN:", evt.detail?.message ?? evt.detail);
});
const interest = new Interest(new Name("/spike/clj"), Interest.CanBePrefix);
try {
  const data = await consume(interest, { retx: 2 });
  console.log("GOT", data.name.toString());
} catch (err) {
  console.error("ERR", err?.message || err);
}
face.close();
