const N = Number(process.argv[2] || 100);
const CONCURRENCY = Number(process.argv[3] || 10);
const URL = "http://127.0.0.1:18081/payload-clj.txt";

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

// warmup
for (let i = 0; i < 5; i++) {
  await fetch(URL).then((r) => r.arrayBuffer());
}

const times = [];
for (let i = 0; i < N; i++) {
  const t0 = performance.now();
  const res = await fetch(URL);
  const buf = await res.arrayBuffer();
  times.push(performance.now() - t0);
}

const concurrentRuns = [];
const t0 = performance.now();
await Promise.all(Array.from({ length: CONCURRENCY }, async () => {
  const a = performance.now();
  const res = await fetch(URL);
  await res.arrayBuffer();
  concurrentRuns.push(performance.now() - a);
}));
const concurrentTotal = performance.now() - t0;

console.log(JSON.stringify({
  transport: "http",
  n: N,
  concurrency: CONCURRENCY,
  sequential: stats(times),
  concurrent: { totalMs: +concurrentTotal.toFixed(2), perRun: stats(concurrentRuns) },
}, null, 2));
