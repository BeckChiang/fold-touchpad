// 最小下载器：沙箱里 curl 的 schannel 不可用，改用 node 的 fetch + OpenSSL。
// 用法：node fetch.mjs <url> <outPath>
import { Readable } from 'node:stream'
import { pipeline } from 'node:stream/promises'
import { createWriteStream, existsSync, statSync } from 'node:fs'

const [url, out] = process.argv.slice(2)
if (!url || !out) {
  console.error('usage: node fetch.mjs <url> <out>')
  process.exit(2)
}

if (existsSync(out) && statSync(out).size > 1024 * 1024) {
  console.log(`skip (exists ${statSync(out).size} bytes): ${out}`)
  process.exit(0)
}

const started = Date.now()
const res = await fetch(url, { redirect: 'follow' })
if (!res.ok) {
  console.error(`HTTP ${res.status} ${res.statusText} for ${url}`)
  process.exit(1)
}

await pipeline(Readable.fromWeb(res.body), createWriteStream(out))
const size = statSync(out).size
const secs = ((Date.now() - started) / 1000).toFixed(1)
console.log(`ok ${out} ${(size / 1048576).toFixed(1)}MB in ${secs}s`)
