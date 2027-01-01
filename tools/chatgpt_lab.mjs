// A stand-in on this Mac for OpenAI's sign-in and models, for the test app on an emulator. Nothing of it is real, and nothing goes out.
//   node tools/chatgpt_lab.mjs 9458        then: adb reverse tcp:9458 tcp:9458, and CallLab "do plan-on" with "words 9458"
//   curl 'http://127.0.0.1:9458/lab?mode=limit'   ok | limit | late-limit | spent (the access token is refused) | dead (its renewal too) | no-revoke | down
//   curl 'http://127.0.0.1:9458/lab?left=3'       three answers, then the limit
//   curl  http://127.0.0.1:9458/lab               what was asked since the last time, one JSON line each. Tokens are only ever named by their kind.
import crypto from 'node:crypto'; import http from 'node:http'
const { publicKey, privateKey } = crypto.generateKeyPairSync('rsa', { modulusLength: 2048 }), b64 = x => Buffer.from(typeof x === 'string' ? x : JSON.stringify(x)).toString('base64url')
let mode = 'ok', left = Infinity, wait = 0, n = 0, q = null, log = [], life = 3600, bad = '', answers = 0
const FULL = { code: 'subscription_sharing_usage_limit_exceeded', message: 'limit' }, REFUSED = new Set(['prompt_cache_options', 'max_output_tokens', 'max_tool_calls', 'background', 'metadata', 'truncation', 'user', 'temperature', 'top_p'])
const kind = h => { const t = (h.authorization ?? '').replace('Bearer ', ''); return t.startsWith('sk-') ? 'key' : t === 'access-' + n ? 'subscription' : t.startsWith('access-') ? 'old subscription' : 'none' }
const wrong = (body, ws) => Object.keys(body).filter(k => REFUSED.has(k)).concat(JSON.stringify(body.input).includes('prompt_cache_breakpoint') ? ['prompt_cache_breakpoint'] : [], body.service_tier === 'fast' ? ['service_tier'] : [],
  ws ? [] : [body.stream === true ? '' : 'stream', body.store === false ? '' : 'store', Array.isArray(body.input) ? '' : 'input', body.previous_response_id ? 'previous_response_id' : ''].filter(Boolean))
/** The answer that fits the form that was asked for. */
const words = body => { const name = body.text?.format?.name, last = JSON.stringify(body.input ?? '')
  if (name === 'android_step' && !body.previous_response_id && last.includes('pics_'))
    return JSON.stringify({ skills: [], steps: [{ note: 'Looking it up', effect: 'NONE', act: { op: 'FindPictures', query: 'search a lamp', several: false } }], notes: '' })
  if (name === 'app_map') { const form = JSON.stringify(body.text.format.schema), said = body.input.at(-1).content.at(-1).text, all = (said.startsWith('[') ? JSON.parse(said)[0].controls : [{ n: 1 }]).map(c => ({ page: 1, n: c.n, does: 'opens', worth: 'some', shows: 'a page', leaves: 'nothing', at_once: 'no' }))
    return JSON.stringify(form.includes('"what"') ? { why: 'it moved', what: 'moved' } : form.includes('"controls"') ? { controls: all } : { pages: [], addresses: [] }) }
  if (name === 'android_step') return JSON.stringify({ skills: [], steps: [{ note: 'Answering', effect: 'NONE', act: { op: 'Finish', text: 'The stand-in answers number ' + ++answers + '.', evidence: '', announce: true } }], notes: '' })
  if (name === 'conversation_summary') return JSON.stringify({ narrative: 'They tried the lab.', new_items: [], corrections: [] })
  if (name === 'chat_follow_up') return JSON.stringify({ relation: 'NEXT', of: [] })
  return last.includes('search') ? 'Found it: 42.' : '{}' }
const item = body => ({ type: 'message', id: 'msg_1', role: 'assistant', status: 'completed', content: [{ type: 'output_text', text: words(body), annotations: [] }] })
const usage = { input_tokens: 900, input_tokens_details: { cached_tokens: 0 }, output_tokens: 20, output_tokens_details: { reasoning_tokens: 0 } }
/** The events of one answer. Over HTTP the end holds no output, as on a real subscription. */
const events = (body, ws) => { const id = 'resp_' + crypto.randomUUID(), end = (type, more) => ({ type, response: { id, status: type.slice(9), service_tier: 'default', usage, output: [], ...more } })
  const off = wrong(body, ws); if (off.length) return [{ type: 'error', status: 400, error: { code: 'subscription_sharing_unsupported_capability', param: off[0], message: off.join() } }]
  if (left-- <= 0) mode = 'limit'
  if (mode === 'limit') return [ws ? { type: 'error', status: 429, error: FULL } : end('response.failed', { error: FULL })]
  if (body.generate === false) return [end('response.completed')]
  const it = item(body), delta = { type: 'response.output_text.delta', item_id: it.id, output_index: 0, content_index: 0, delta: it.content[0].text }
  if (mode === 'late-limit') return [end('response.failed', { error: FULL })]
  const search = body.tools?.some(t => t.name === 'web_search' || t.type === 'web_search') && JSON.stringify(body.input).includes('lookup_')
  const output = search ? [{ type: 'web_search_call', id: 'web_1', status: 'completed', action: { type: 'search', sources: [{ url: 'https://example.org/lamp' }] } }, it] : [it]
  return [...(search ? [{ type: 'response.web_search_call.searching' }] : []), { ...delta, output_index: output.length - 1 },
    ...output.map((item, output_index) => ({ type: 'response.output_item.done', output_index, item })), end('response.completed', ws ? { output } : {})] }
const note = (what, more) => log.push({ what, ...more })
const refusal = h => kind(h) !== 'subscription' || mode === 'spent' || mode === 'dead' ? [401, { detail: 'not accepted' }] : null
const frame = t => { const d = Buffer.from(t), h = d.length < 126 ? Buffer.from([129, d.length]) : d.length < 65536 ? Buffer.from([129, 126, d.length >> 8, d.length & 255]) : (() => { const x = Buffer.alloc(10); x[0] = 129; x[1] = 127; x.writeBigUInt64BE(BigInt(d.length), 2); return x })(); return Buffer.concat([h, d]) }

const server = http.createServer((req, res) => { const parts = []; req.on('data', d => parts.push(d)).on('end', () => {
  const text = Buffer.concat(parts).toString(), url = new URL(req.url, 'http://lab'), f = new URLSearchParams(text), out = (c, j) => res.writeHead(c, { 'Content-Type': 'application/json' }).end(j ? JSON.stringify(j) : '')
  if (url.pathname === '/lab') { const p = url.searchParams; mode = p.get('mode') ?? mode; life = Number(p.get('life') ?? life); bad = p.get('bad') ?? bad; wait = Number(p.get('wait') ?? wait); left = Number(p.get('left') ?? Infinity); const all = log.map(x => JSON.stringify(x)).join('\n'); log = []; return res.end(all + '\n') }
  if (mode === 'down' && url.pathname !== '/api/accounts/authorize') return req.socket.destroy()
  if (url.pathname === '/api/accounts/authorize') {
    q = url.searchParams; note('page', { client: q.get('client_id'), name: q.get('agent_name_hint'), scope: q.get('scope'), back: q.get('redirect_uri') })
    const go = x => q.get('redirect_uri') + '?' + new URLSearchParams({ ...x, state: q.get('state'), iss: 'https://auth.openai.com' })
    return res.writeHead(200, { 'Content-Type': 'text/html' }).end('<meta name=viewport content="width=device-width"><title>Stand-in</title><body style="font:28px sans-serif;margin:2em">A stand-in for the sign-in<p><a href="' +
      go({ code: 'c1', scope: q.get('scope'), client_id: 'oaiapp_lab' }).replaceAll('&', '&amp;') + '">Allow it</a><p style="margin-top:3em"><a href="' + go({ error: 'access_denied' }).replaceAll('&', '&amp;') + '">Refuse it</a>') }
  if (url.pathname.includes('jwks')) return out(200, { keys: [{ ...publicKey.export({ format: 'jwk' }), kid: 'k' }] })
  if (url.pathname.endsWith('/revoke')) { note('revoke', { right: f.get('token') === 'refresh-' + n }); return out(mode === 'no-revoke' ? 503 : 200) }
  if (url.pathname.endsWith('/token')) {
    const kept = f.get('grant_type') === 'refresh_token'; note(kept ? 'renewal' : 'code', { client: f.get('client_id') })
    if (kept) { if (mode === 'dead' || f.get('refresh_token') !== 'refresh-' + n) return out(400, { error: 'invalid_grant' }); n++; if (mode === 'spent') mode = 'ok'; return out(200, { access_token: 'access-' + n, refresh_token: 'refresh-' + n, expires_in: life }) }
    if (crypto.createHash('sha256').update(f.get('code_verifier')).digest('base64url') !== q.get('code_challenge') || f.get('redirect_uri') !== q.get('redirect_uri')) return out(400, { error: 'invalid_grant' })
    const head = b64({ alg: 'RS256', kid: 'k' }) + '.' + b64({ iss: 'https://auth.openai.com', aud: ['oaiapp_lab'], nonce: bad === 'nonce' ? 'x' : q.get('nonce'), exp: Math.floor(Date.now() / 1000) + 99, sub: 'nobody' }); n++
    return out(200, { access_token: 'access-' + n, refresh_token: 'refresh-' + n, expires_in: life, scope: q.get('scope'), id_token: head + '.' + crypto.sign('sha256', Buffer.from(head), privateKey).toString('base64url') }) }
  if (url.pathname === '/v1/responses' && req.method === 'POST') {
    const body = JSON.parse(text); note('http', { with: kind(req.headers), form: body.text?.format?.name, tier: body.service_tier, tools: body.tools?.map(t => t.type), model: body.model, wrong: kind(req.headers) === 'key' ? [] : wrong(body, false) })
    const no = refusal(req.headers); if (no) return out(...no); if (mode === 'limit') return out(429, { error: FULL })
    res.writeHead(200, { 'Content-Type': 'text/event-stream' }); for (const e of events(body, false)) res.write('event: ' + e.type + '\ndata: ' + JSON.stringify(e) + '\n\n'); return res.end() }
  if (req.method === 'HEAD') return out(405)
  note('other', { with: kind(req.headers), path: url.pathname }); out(401, { error: { code: 'lab', message: 'not in the lab' } })
}) })
server.on('upgrade', (req, s) => {
  const no = refusal(req.headers); note('line', { with: kind(req.headers), path: req.url, refused: no?.[0] }); s.on('error', () => {})
  if (no) { const t = JSON.stringify(no[1]); return s.end('HTTP/1.1 ' + no[0] + ' No\r\nContent-Length: ' + t.length + '\r\n\r\n' + t) }
  s.write('HTTP/1.1 101 Switching\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ' + crypto.createHash('sha1').update(req.headers['sec-websocket-key'] + '258EAFA5-E914-47DA-95CA-C5AB0DC85B11').digest('base64') + '\r\n\r\n')
  let held = Buffer.alloc(0); s.on('data', d => { held = Buffer.concat([held, d]); while (held.length > 5) {
    let size = held[1] & 127, at = 2; if (size === 126) { size = held.readUInt16BE(2); at = 4 } else if (size === 127) { if (held.length < 10) return; size = Number(held.readBigUInt64BE(2)); at = 10 }
    if (held.length < at + 4 + size) return; const mask = held.subarray(at, at + 4), data = Buffer.from(held.subarray(at + 4, at + 4 + size)), op = held[0] & 15; for (let i = 0; i < size; i++) data[i] ^= mask[i & 3]; held = held.subarray(at + 4 + size)
    if (op === 9) { s.write(Buffer.from([138, 0])); continue } if (op === 8) return s.end(); if (op !== 1) continue
    const body = JSON.parse(data); note('step', { ahead: body.generate === false, after: !!body.previous_response_id, tier: body.service_tier, form: body.text?.format?.name, wrong: wrong(body, true) }); const said = events(body, true); setTimeout(() => { for (const e of said) if (!s.destroyed) s.write(frame(JSON.stringify(e))) }, wait) } })
})
server.listen(Number(process.argv[2] ?? 9458), '127.0.0.1')
