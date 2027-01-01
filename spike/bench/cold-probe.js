import { WsTransport } from "@ndn/ws-transport";
import { consume } from "@ndn/endpoint";
import { Interest, Name } from "@ndn/packet";

// Cold-probe: fetch a brand-new name that cannot be a CS hit, forcing the
// producer path. Run 5 times with distinct names.
const face = await WsTransport.createFace({}, "ws://127.0.0.1:19696");
const times = [];
for (let i = 0; i < 5; i++) {
  const name = `/spike/clj/v-cold-probe-${i}-${Date.now()}`;
  const t0 = performance.now();
  const data = await consume(new Interest(new Name(name)), { retx: 2 });
  times.push(performance.now() - t0);
  if (i === 0) {
    console.log("sample content:", JSON.stringify(new TextDecoder().decode(data.content).split("\n")[0]),
      "data bytes:", data.content.length);
  }
}
times.sort((a, b) => a - b);
console.log("producer-path (CS miss) ms:", times.map((t) => +t.toFixed(2)).join(", "));
face.close();
