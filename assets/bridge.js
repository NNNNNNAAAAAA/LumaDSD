// An expression invoked by PluginService in a fresh, isolated QuickJS runtime.
(async function (script, input) {
    const query = obj => Object.keys(obj || {}).map(k =>
        encodeURIComponent(k) + '=' + encodeURIComponent(obj[k])).join('&')
    function sendHttp(options) {
        let url = options.url
        if (options.params) url += (url.includes('?') ? '&' : '?') + query(options.params)
        const data = options.data ?? options.body ?? (options.form && query(options.form))
        const body = typeof data === 'string' ? data : JSON.stringify(data)
        const reply = __http(JSON.stringify({
            url, method: (options.method || 'GET').toUpperCase(), body,
            form: !!options.form || /x-www-form-urlencoded/i.test(
                options.headers?.['Content-Type'] || options.headers?.['content-type'] || '')
        }))
        if (reply == null) throw Error('Request denied')
        let parsed = reply
        try { parsed = JSON.parse(reply) } catch (_) {}
        return { status: 200, statusCode: 200, data: parsed, body: parsed, headers: {} }
    }
    const axios = async (arg, opts) => sendHttp(typeof arg === 'string' ? {...opts,url:arg} : arg)
    axios.get = (url, opts) => axios(url, opts)
    axios.post = (url, data, opts) => axios(url, {...opts, method:'POST',data})
    axios.default = axios
    axios.request = axios
    const qs = { stringify:query }
    qs.default = qs
    function require(id) {
        if (id === 'axios') return axios
        if (id === 'qs' || id === 'querystring') return qs
        throw Error('Unsupported dependency')
    }
    let init, handler
    globalThis.console = { log(){}, warn(){}, error(){}, info(){}, debug(){} }
    globalThis.lx = {
        EVENT_NAMES:{request:'request', inited:'inited', updateAlert:'updateAlert'},
        env:'mobile', version:'2.0.0', currentScriptInfo:{name:input.name, rawScript:script},
        on(event, fn) { if (event === 'request') handler = fn },
        send(event, value) { if (event === 'inited') init = value },
        request(url, options, callback) {
            let cancelled = false
            Promise.resolve().then(() => {
                if (cancelled) return
                let r
                try { r = sendHttp({...options,url}) } catch(e) { callback(e); return }
                callback(null, r, r.body)
            })
            return () => { cancelled = true }
        }
    }
    const mod = {exports:{}}
    new Function('module','exports','require',script)(mod, mod.exports, require)
    for (let i=0;i<16 && handler && !init;i++) await Promise.resolve()
    const plugin = mod.exports.default || mod.exports
    if (handler && init?.sources && init.status !== false) {
        const sources = {}
        for (const [k,v] of Object.entries(init.sources))
            if (/^(kw|kg|tx|wy|mg|local)$/.test(k) && v.actions?.includes('musicUrl'))
                sources[k] = v.qualitys || []
        if (input.op === 'init') return JSON.stringify({kind:'LX',sources})
        const {source,musicInfo} = input.item
        const quality = sources[source]
        const type = input.quality || ['flac24bit','flac','320k','128k'].find(q => quality.includes(q)) || null
        const url = await handler({source, action:'musicUrl', info:{type,musicInfo}})
        return JSON.stringify({url})
    }
    if (typeof plugin?.search !== 'function') throw Error('Missing search')
    if (input.op === 'init') return JSON.stringify({kind:'MusicFree',name:plugin.platform})
    if (input.op === 'search') {
        const result = await plugin.search(input.query,input.page,'music')
        const rows = Array.isArray(result) ? result : result.data
        return JSON.stringify({tracks:rows.slice(0,100),more:result.isEnd===false && rows.length>0})
    }
    const item = input.item
    const q = input.quality || ['super','high','standard','low'].find(k => item.qualities?.[k]) || 'standard'
    let r = plugin.getMediaSource ? await plugin.getMediaSource(item, q) : item.qualities?.[q] || item
    if (r?.headers && Object.keys(r.headers).length) throw Error('Custom headers unavailable')
    return JSON.stringify({url:typeof r === 'string' ? r : r?.url || item.url})
})
