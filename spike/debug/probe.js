import { Data } from "@ndn/packet";
import { Decoder } from "@ndn/tlv";

const hex = process.argv[2].replace(/\s/g, "");
const bytes = Uint8Array.from(hex.match(/../g).map((h) => parseInt(h, 16)));
console.log("hex chars:", hex.length, "bytes:", bytes.length);
console.log("first:", Array.from(bytes.slice(0, 8)).map((b) => b.toString(16)).join(" "));
const data = Data.decodeFrom(new Decoder(bytes));
console.log("name:", data.name.toString());
console.log("signatureType:", data.signatureType);
console.log("content:", JSON.stringify(new TextDecoder().decode(data.content)));
