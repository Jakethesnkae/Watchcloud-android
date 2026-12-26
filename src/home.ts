import {near} from "../modules/player"

let last = {at: -Infinity, found: Promise.resolve<{address: string}[]>([])}
/** What answered on the network lately, so a film doesn't wait for it every time. */
export const heard = () => { if (performance.now() - last.at > 300000) last = {at: performance.now(), found: near().catch(() => [])}; return last.found }

const PRIVATE = /^https?:\/\/(127|10|192\.168|172\.(1[6-9]|2\d|3[01]))(\.\d+)+(:\d+)?(\/[\w./-]*)?$/i
async function ask(at: string, path: string, id: string) {
  const stop = new AbortController(), timer = setTimeout(() => stop.abort(), 1500)
  try { if (!(await (await fetch(at + path, {signal: stop.signal})).text()).includes(`"${id}"`)) throw Error("another server"); return at } finally { clearTimeout(timer) }
}
/** Where a server of someone's is on this network, or "". An address only counts if a server with this id answers there, because the sign-in goes to it next. The Windows app does the same in src/near.ts. */
export async function home(o: {type?: unknown, id?: unknown, tried?: unknown}): Promise<string> {
  const id = String(o.id ?? ""), path = o.type === "plex" ? "/identity" : "/System/Info/Public"
  if (!/^[\w-]{6,80}$/.test(id)) return ""
  const first = (list: unknown[]) => new Promise<string>(ok => {
    const tries = [...new Set(list.map(String))].filter(a => PRIVATE.test(a)).slice(0, 24).map(a => ask(a.replace(/\/+$/, ""), path, id).then(ok, () => {}))
    void Promise.all(tries).then(() => ok(""))
  })
  return await first(Array.isArray(o.tried) ? o.tried : []) || first((await heard()).map(n => n.address))
}
