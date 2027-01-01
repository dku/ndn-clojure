import { WsTransport } from "@ndn/ws-transport";
import { consume } from "@ndn/endpoint";
import { Data, Interest, LLVerify, Name } from "@ndn/packet";
import { Decoder, Encoder } from "@ndn/tlv";
import { writeFileSync } from "node:fs";

const WS_URL = "ws://127.0.0.1:19696";
const PREFIX = "/spike/clj";
const HEX_KEY = "742aff5ddd2d334885c92014e6a2569b826c4d58c1b75dc363983bfb46cf85a4";
const TRUST = "/spike/clj/KEY/758b9699";
const MODE = process.argv[2] || "none";
const N = Number(process.argv[3] || 100);
const CONCURRENCY = Number(process.argv[4] || 10);

const stats = (arr) => {
  const s = [...arr].sort((a, b) => a - b);
  const q = (p) => s[Math.min(s.length - 1, Math.floor(p * s.length))];
  return {
    n: s.length,
    min: +s[0].toFixed(2),
    p50: +q(0.5).toFixed(2),
    p95: +q(0.95).toFixed(2),
    max: +s[s.length - 1].toFixed(2),
    mean: +(s.reduce((a, b) => a + b, 0) / s.length).toFixed(2),
  };
};

async function llVerifyWith(webKey, input, sig) {
  const ok = await crypto.subtle.verify({ name: "Ed25519" }, webKey, sig, input);
  if (!ok) {
    throw new Error("Ed25519 signature mismatch");
  }
}

async function makeRawVerifier(hex) {
  const keyBytes = Uint8Array.from(hex.match(/../g).map((h) => parseInt(h, 16)));
  const webKey = await crypto.subtle.importKey("raw", keyBytes, { name: "Ed25519" }, false, ["verify"]);
  return {
    verify: async (pkt) => {
      await pkt[LLVerify.OP]((input, sig) => llVerifyWith(webKey, input, sig));
    },
  };
}

async function fetchCert(trustName) {
  const certInterest = new Interest(new Name(`${trustName}/self`), Interest.CanBePrefix);
  const t0 = performance.now();
  const certData = await consume(certInterest, { retx: 2 });
  const ms = performance.now() - t0;
  const trust = new Name(trustName);
  if (!trust.isPrefixOf(certData.name) || certData.name.length !== trust.length + 2 ||
      certData.name.get(trust.length)?.text !== "self" || certData.contentType !== 2) {
    throw new Error(`invalid certificate ${certData.name}`);
  }
  const webKey = await crypto.subtle.importKey("spki", certData.content, { name: "Ed25519" }, false, ["verify"]);
  await certData[LLVerify.OP]((input, sig) => llVerifyWith(webKey, input, sig));
  const verifier = {
    verify: async (pkt) => {
      const kl = pkt.sigInfo?.keyLocator?.name;
      if (!kl || !trust.equals(kl)) {
        throw new Error(`KeyLocator ${kl} is not ${trustName}`);
      }
      await pkt[LLVerify.OP]((input, sig) => llVerifyWith(webKey, input, sig));
    },
  };
  return { certData, verifier, certMs: ms };
}

const face = await WsTransport.createFace({}, WS_URL);

let verifier = null;
let certMs = null;
let certBytes = null;

if (MODE === "raw") {
  verifier = await makeRawVerifier(HEX_KEY);
} else if (MODE === "trust") {
  const c = await fetchCert(TRUST);
  verifier = c.verifier;
  certMs = +c.certMs.toFixed(2);
  certBytes = Encoder.encode(c.certData).length;
}

const latestInterest = new Interest(new Name(`${PREFIX}/latest`));
const latestBytes = Encoder.encode(latestInterest).length;

async function fetchLatest() {
  const t0 = performance.now();
  const data = await consume(new Interest(new Name(`${PREFIX}/latest`)), { retx: 0, verifier });
  return { ms: performance.now() - t0, data };
}

async function fetchData(version) {
  const t0 = performance.now();
  const data = await consume(new Interest(new Name(`${PREFIX}/${version}`)), { retx: 0, verifier });
  return { ms: performance.now() - t0, data };
}

// resolve version once
const { data: latestData, ms: resolveMs } = await fetchLatest();
const version = new TextDecoder().decode(latestData.content).trim();
const appData = (await fetchData(version)).data;

const latestTimes = [resolveMs];
const dataTimes = [];

// warmup 5
for (let i = 0; i < 5; i++) {
  await fetchLatest();
  const r = await fetchData(version);
  if (i === 0) {
    // keep first warmup measurement anyway
  }
}

// sequential
for (let i = 0; i < N; i++) {
  latestTimes.push((await fetchLatest()).ms);
  dataTimes.push((await fetchData(version)).ms);
}

// concurrent
const concurrentRuns = [];
const t0 = performance.now();
await Promise.all(Array.from({ length: CONCURRENCY }, async () => {
  const a = performance.now();
  await fetchLatest();
  await fetchData(version);
  concurrentRuns.push(performance.now() - a);
}));
const concurrentTotal = performance.now() - t0;

const result = {
  mode: MODE,
  n: N,
  concurrency: CONCURRENCY,
  sizes: {
    interestLatest: latestBytes,
    interestData: Encoder.encode(new Interest(new Name(`${PREFIX}/${version}`))).length,
    interestCert: MODE === "trust" ? Encoder.encode(new Interest(new Name(`${TRUST}/self`), Interest.CanBePrefix)).length : null,
    dataLatest: Encoder.encode(latestData).length,
    dataApp: Encoder.encode(appData).length,
    certData: certBytes,
  },
  cert: MODE === "trust" ? { ms: certMs } : null,
  latest: stats(latestTimes),
  data: stats(dataTimes),
  concurrent: { totalMs: +concurrentTotal.toFixed(2), perRun: stats(concurrentRuns) },
};

console.log(JSON.stringify(result, null, 2));
writeFileSync(`bench/results/${MODE}.json`, JSON.stringify(result, null, 2));
face.close();
