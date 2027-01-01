// Bundles the NDNts browser pieces and exposes them on globalThis.NDN.
// esbuild resolves the packages' "module" entries (browser builds).
// Loaded before main.js; the ndn-reframe effects read the globals.
// Writes (POST Interests) use consume too: WsTransport.createFace registers
// the face with NDNts' default forwarder, which consume uses.
import { consume } from "@ndn/endpoint";
import { WsTransport } from "@ndn/ws-transport";
import { Interest, Name, LLVerify } from "@ndn/packet";

globalThis.NDN = { consume, WsTransport, Interest, Name, LLVerify };
