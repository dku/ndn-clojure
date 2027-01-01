import { WsTransport } from "@ndn/ws-transport";
import { consume } from "@ndn/endpoint";
import { Interest, Name } from "@ndn/packet";

const face = await WsTransport.createFace({}, "ws://127.0.0.1:19696");
const interest = new Interest(new Name("/spike/clj"), Interest.CanBePrefix);
try {
  const data = await consume(interest, { retx: 2 });
  console.log("GOT", data.name.toString(), JSON.stringify(new TextDecoder().decode(data.content)));
} catch (err) {
  console.error("ERR", err?.message || err);
}
face.close();
