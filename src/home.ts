import {near} from "../modules/player"

let last = {at: -Infinity, found: Promise.resolve<{address: string}[]>([])}
/** What answered on the network lately, so a film doesn't wait for it every time. */
export const heard = () => { if (performance.now() - last.at > 300000) last = {at: performance.now(), found: near().catch(() => [])}; return last.found }

const PRIVATE = /^https?:\/\/(127|10|192\.168|172\.(1[6-9]|2\d|3[01]))(\.\d+)+(:\d+)?(\/[\w./-]*)?$/i
const INFO = "/System/Info/Public"
/** fetch that gives up in time. React Native has no AbortSignal.timeout. */
async function get<T>(url: string, wait: number, read: (r: Response) => Promise<T>, more: RequestInit = {}) {
  const stop = new AbortController(), timer = setTimeout(() => stop.abort(), wait)
  try { return await read(await fetch(url, {...more, signal: stop.signal})) } finally { clearTimeout(timer) }
}
const lately = new Map<string, {at: number, found: Promise<string>}>()
/** Where a server of someone's is on this network, or "". An address only counts if a server with this id answers there, because the sign-in goes to it next. The Windows app does the same in src/near.ts. */
export function home(o: {type?: unknown, id?: unknown, tried?: unknown}): Promise<string> {
  const id = String(o.id ?? ""), path = o.type === "plex" ? "/identity" : INFO, tried = Array.isArray(o.tried) ? o.tried.map(String) : [], key = [path, id, ...tried].join(" "), known = lately.get(key)
  if (!/^[\w-]{6,80}$/.test(id)) return Promise.resolve("")
  if (known && performance.now() - known.at < 60000) return known.found
  const first = (list: string[]) => new Promise<string>(ok => {
    const tries = [...new Set(list)].filter(a => PRIVATE.test(a)).slice(0, 24).map(a => a.replace(/\/+$/, "")).map(a => get(a + path, 1500, r => r.text()).then(text => { if (text.includes(`"${id}"`)) ok(a) }, () => {}))
    void Promise.all(tries).then(() => ok(""))
  })
  const found = first(tried).then(async at => at || first((await heard()).map(n => n.address)))
  lately.set(key, {at: performance.now(), found})
  return found
}

/** Which server answers at an address on this network, as someone typed it. */
export async function who(address: unknown): Promise<{id: string, name: string} | null> {
  const typed = String(address).trim(), at = (typed.includes("://") ? typed : "http://" + typed).replace(/\/+$/, "")
  if (!PRIVATE.test(at)) return null
  const {Id, ServerName} = await get(at + INFO, 1500, r => r.json()).catch(() => ({})) as {Id?: unknown, ServerName?: unknown}
  return typeof Id === "string" && Id ? {id: Id, name: String(ServerName ?? "")} : null
}

const MOST = 16 << 20   // Binjy takes no more, because films don't go this way
/** Asks a server on this network what Binjy, which runs somewhere else, wants to know from it. Status 0: it isn't here. The answer's data is base64. */
export async function carry(o: {id?: unknown, tried?: unknown, method?: unknown, path?: unknown, headers?: unknown, body?: unknown}) {
  const at = await home(o), method = String(o.method), path = String(o.path)
  if (!at || !["GET", "POST", "DELETE"].includes(method) || !path.startsWith("/")) return {status: 0}
  const headers = Object.fromEntries(Object.entries(o.headers ?? {}).filter(([k, v]) => /^(accept|authorization|content-type|range|user-agent|x-[\w-]+)$/i.test(k) && typeof v === "string"))
  // React Native loads an answer whole before it tells the size, so whole films are turned away by their address.
  if (/^\/videos\/[^/]+\/stream/i.test(path)) return {status: 413}
  return get(at + path, 18000, async r => {
    if (Number(r.headers.get("content-length")) > MOST) return {status: 413}
    const blob = await r.blob(), data = await new Promise<string>((ok, no) => { const f = new FileReader(); f.onload = () => ok(String(f.result).split(",")[1] ?? ""); f.onerror = () => no(f.error); f.readAsDataURL(blob) })
    return {status: r.status, type: r.headers.get("content-type") ?? "", range: r.headers.get("content-range") ?? "", data}
  }, {method, headers, body: method === "POST" && o.body ? String(o.body) : undefined})
}
