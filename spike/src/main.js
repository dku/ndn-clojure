import { WsTransport } from "@ndn/ws-transport";
import { consume } from "@ndn/endpoint";
import { Data, Interest, LLVerify, Name } from "@ndn/packet";
import { Decoder, Encoder } from "@ndn/tlv";

const WS_URL = "ws://127.0.0.1:19696";
const params = new URLSearchParams(location.search);
const PREFIX = params.get("name") || "/spike/hello";
const KEY_HEX = (params.get("key") || "").trim();
const TRUST = (params.get("trust") || "").trim();

const $status = document.querySelector("#status");
const $log = document.querySelector("#log");
const $button = document.querySelector("#fetch");
const $ws = document.querySelector("#ws-url");
const $name = document.querySelector("#name");
const $key = document.querySelector("#key");

$ws.textContent = WS_URL;
$name.textContent = PREFIX;
$key.textContent = TRUST
  ? `trust=${TRUST} (certificate chain)`
  : KEY_HEX
    ? `${KEY_HEX.slice(0, 16)}…${KEY_HEX.slice(-8)} (Ed25519, pinned raw)`
    : "none (no ?trust= or ?key= param, fetching without verification)";

const results = [];
const verifyResults = [];

function log(line) {
  const stamp = new Date().toISOString().slice(11, 23);
  $log.textContent += `[${stamp}] ${line}\n`;
  $log.scrollTop = $log.scrollHeight;
}

function setStatus(text, state) {
  $status.textContent = text;
  $status.dataset.state = state;
}

let face;
let verifier = null;
const trustInfo = [];

async function llVerifyWith(webKey, input, sig) {
  const ok = await crypto.subtle.verify({ name: "Ed25519" }, webKey, sig, input);
  if (!ok) {
    throw new Error("Ed25519 signature mismatch");
  }
}

async function makeRawVerifier(hex) {
  const keyBytes = Uint8Array.from(hex.match(/../g).map((h) => parseInt(h, 16)));
  if (keyBytes.length !== 32) {
    throw new Error(`public key must be 32 bytes, got ${keyBytes.length}`);
  }
  const webKey = await crypto.subtle.importKey(
    "raw", keyBytes, { name: "Ed25519" }, false, ["verify"]);
  return {
    verify: async (pkt) => {
      await pkt[LLVerify.OP]((input, sig) => llVerifyWith(webKey, input, sig));
    },
  };
}

async function fetchCert(trustName) {
  // Fetch the self-signed certificate for the pinned key name, check its
  // name and ContentType, verify its self-signature with the embedded key,
  // and return a verifier that also enforces the KeyLocator policy.
  const certInterest = new Interest(new Name(`${trustName}/self`), Interest.CanBePrefix);
  log(`>I cert ${certInterest.name}`);
  const certData = await consume(certInterest, { retx: 2 });
  log(`<D cert ${certData.name} (${certData.content.length} bytes)`);

  const trust = new Name(trustName);
  if (!trust.isPrefixOf(certData.name)) {
    throw new Error(`cert name ${certData.name} is not under ${trustName}`);
  }
  if (certData.name.length !== trust.length + 2) {
    throw new Error(`cert name ${certData.name} must be <key-name>/self/<version>`);
  }
  if (certData.name.get(trust.length)?.text !== "self") {
    throw new Error(`cert name ${certData.name} must contain /self`);
  }
  if (certData.contentType !== 2) {
    throw new Error(`cert ContentType ${certData.contentType} is not KEY(2)`);
  }

  const webKey = await crypto.subtle.importKey(
    "spki", certData.content, { name: "Ed25519" }, false, ["verify"]);
  await certData[LLVerify.OP]((input, sig) => llVerifyWith(webKey, input, sig));

  const keyName = trust;
  const verifier = {
    verify: async (pkt) => {
      const kl = pkt.sigInfo?.keyLocator?.name;
      if (!kl || !keyName.equals(kl)) {
        throw new Error(`KeyLocator ${kl ? kl.toString() : "(none)"} is not ${trustName}`);
      }
      await pkt[LLVerify.OP]((input, sig) => llVerifyWith(webKey, input, sig));
    },
  };
  log(`cert self-signature ok; policy: KeyLocator must be ${trustName}`);
  return { verifier, keyName: trustName, certName: certData.name.toString() };
}

async function connect() {
  log(`connecting ${WS_URL}`);
  face = await WsTransport.createFace({}, WS_URL);
  log("face open");
  if (TRUST) {
    const t = await fetchCert(TRUST);
    verifier = t.verifier;
    trustInfo.push({ trust: TRUST, certName: t.certName, ok: true });
    log(`trust established via certificate ${t.certName}`);
  } else if (KEY_HEX) {
    verifier = await makeRawVerifier(KEY_HEX);
    log(`verifier ready: Ed25519, public key ${KEY_HEX}`);
  }
  setStatus("connected", "ok");
  $button.disabled = false;
}

async function fetchOnce(label, target, canBePrefix) {
  const interest = canBePrefix
    ? new Interest(new Name(target), Interest.CanBePrefix)
    : new Interest(new Name(target));
  const t0 = performance.now();
  log(`>I ${label} ${interest.name}`);
  const consumer = consume(interest, { retx: 1, verifier });
  const data = await consumer;
  const ms = performance.now() - t0;
  const text = new TextDecoder().decode(data.content);
  const record = {
    label,
    ms: Number(ms.toFixed(2)),
    name: data.name.toString(),
    bytes: data.content.length,
    nRetx: consumer.nRetx,
    content: text,
    verified: Boolean(verifier),
  };
  results.push(record);
  const stamp = verifier ? " [signature verified]" : "";
  log(`<D ${data.name} (${data.content.length} bytes, ${ms.toFixed(1)} ms, retx=${consumer.nRetx})${stamp}`);
  log(`   ${text.trim()}`);
  return data;
}

async function resolveAppName() {
  // Discovery pattern: /spike/clj/latest points at the current version.
  const target = `${PREFIX}/latest`;
  const interest = new Interest(new Name(target));
  const t0 = performance.now();
  log(`>I latest ${interest.name}`);
  const consumer = consume(interest, { retx: 1, verifier });
  const latestData = await consumer;
  const version = new TextDecoder().decode(latestData.content).trim();
  const ms = performance.now() - t0;
  const stamp = verifier ? ", signature verified" : "";
  log(`<D latest ${latestData.name} -> version ${version} (${ms.toFixed(1)} ms${stamp})`);
  return `${PREFIX}/${version}`;
}

async function tamperTest(data) {
  // Re-encode the received Data, flip one byte inside the Content payload,
  // decode the tampered packet, and verify: it must be rejected.
  const wire = Encoder.encode(data);
  const needle = new TextEncoder().encode("Clojure");
  let idx = -1;
  outer: for (let i = 0; i + needle.length <= wire.length; i++) {
    for (let j = 0; j < needle.length; j++) {
      if (wire[i + j] !== needle[j]) {
        continue outer;
      }
    }
    idx = i;
    break;
  }
  if (idx < 0) {
    log("tamper test skipped: content marker not found");
    return;
  }
  const bad = wire.slice();
  bad[idx] ^= 0x20; // flip case: 'C' <-> 'c'
  const tampered = Data.decodeFrom(new Decoder(bad));
  try {
    await verifier.verify(tampered);
    log("TAMPER TEST FAILED: tampered Data still verifies");
    verifyResults.push({ tamperRejected: false });
  } catch (err) {
    log(`tampered Data rejected: ${err.message}`);
    verifyResults.push({ tamperRejected: true });
  }
}

async function run() {
  $button.disabled = true;
  setStatus("fetching...", "wait");
  try {
    const useDiscovery = PREFIX === "/spike/clj";
    const target = useDiscovery ? await resolveAppName() : PREFIX;
    const canBePrefix = !useDiscovery;
    const firstData = await fetchOnce("first", target, canBePrefix);
    if (verifier) {
      await tamperTest(firstData);
    }
    await fetchOnce("second", target, canBePrefix);
    const first = results[results.length - 2];
    const second = results[results.length - 1];
    setStatus(`ok: ${first.ms} ms then ${second.ms} ms`, "ok");
  } catch (err) {
    log(`error: ${err?.stack || err}`);
    setStatus("error", "err");
  } finally {
    $button.disabled = false;
  }
}

$button.addEventListener("click", run);

window.__ndn = {
  get face() { return face; },
  get results() { return results; },
  get verifyResults() { return verifyResults; },
  get trustInfo() { return trustInfo; },
  run,
  fetchOnce,
};

connect()
  .then(run)
  .catch((err) => {
    log(`connect error: ${err?.stack || err}`);
    setStatus("connect error", "err");
  });
