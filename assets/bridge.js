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
            url, method: (options.method || 'GET').toUpperCase(), body, headers:options.headers,
            form: !!options.form || /x-www-form-urlencoded/i.test(
                options.headers?.['Content-Type'] || options.headers?.['content-type'] || '')
        }))
        if (reply == null) throw Error('Request denied')
        let parsed = reply
        try { parsed = JSON.parse(reply) } catch (_) {}
        return { status: 200, statusCode: 200, data: parsed, body: parsed, headers: {},
            ok: true, text: async () => reply, json: async () => JSON.parse(reply) }
    }
    // The host still validates every URL and prompts per domain. Never expose Android settings.
    globalThis.fetch = async (url, opts) => sendHttp({...opts, url})
    globalThis.env = { getUserVariables: () => ({}) }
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
    let init, handler, serving = false
    // Some LX scripts defer registration. Run short startup callbacks on a microtask
    // only, without giving the isolated VM a timer loop or background lifetime.
    const startup = new Set()
    let timerId = 0
    globalThis.setTimeout = (fn, delay = 0, ...args) => {
        if (typeof fn !== 'function' || !(delay >= 0 && delay <= 250) || init || timerId >= 4) return 0
        const id = ++timerId
        startup.add(id)
        Promise.resolve().then(() => {
            if (startup.delete(id) && handler && !init) fn(...args)
        })
        return id
    }
    globalThis.clearTimeout = id => startup.delete(id)
    globalThis.console = { log(){}, warn(){}, error(){}, info(){}, debug(){} }
    globalThis.lx = {
        EVENT_NAMES:{request:'request', inited:'inited', updateAlert:'updateAlert'},
        env:'mobile', version:'2.0.0', currentScriptInfo:{name:input.name, rawScript:script},
        on(event, fn) { if (event === 'request') handler = fn },
        send(event, value) { if (event === 'inited') init = value },
        request(url, options, callback) {
            // A completed registration does not need background update or telemetry calls.
            const idle = !!init && !serving
            let cancelled = false
            Promise.resolve().then(() => {
                if (cancelled) return
                if (idle) { callback(Error('Idle request')); return }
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
        const losslessFirst = init.defaultQuality === 'flac' &&
            Object.values(sources).every(q => Array.isArray(q) && q.includes('flac'))
        if (input.op === 'init') return JSON.stringify({kind:'LX',sources,losslessFirst:losslessFirst || undefined})
        const {source,musicInfo} = input.item
        const quality = sources[source]
        if (!Array.isArray(quality)) throw Error('Unsupported platform')
        if (input.quality && !quality.includes(input.quality)) return JSON.stringify({error:'quality'})
        const type = input.quality || (losslessFirst && 'flac') || ['flac24bit','flac','320k','128k'].find(q => quality.includes(q)) || null
        serving = true
        const info={type,musicInfo:{...musicInfo,source}}
        if (init.lumaRoutes===true && input.route) {
            const events=[]
            info.lumaRoute={skip:input.route.skip || [],only:input.route.only || '',
                report:(p,state)=>{
                    if(events.length<4 && /^(tx|wy|kw|kg)$/.test(p) &&
                        /^(ok|limited|offline|denied|miss)$/.test(state)) events.push([p,state])
                }}
            try {
                const url=await handler({source,action:'musicUrl',info})
                return JSON.stringify({url,events})
            } catch (_) { return JSON.stringify({error:'unavailable',events}) }
        }
        const url = await handler({source, action:'musicUrl', info})
        return JSON.stringify({url})
    }
    const search = typeof plugin?.search === 'function'
    const lists = typeof plugin?.getTopLists === 'function' && typeof plugin?.getTopListDetail === 'function'
    const playlist = typeof plugin?.importPlaylist === 'function'
    if (!search && !lists && !playlist) throw Error('Unsupported interface')
    if (input.op === 'init') return JSON.stringify({kind:'MusicFree',name:plugin.platform,search,lists,playlist})
    if (input.op === 'lists') {
        const groups = await plugin.getTopLists()
        const entries = []
        for (const group of groups) {
            for (const item of (Array.isArray(group.data) ? group.data : [group])) {
                if (item?.title) entries.push({title:item.title,group:group === item ? '' : group.title,item})
                if (entries.length >= 500) return JSON.stringify({lists:entries})
            }
        }
        return JSON.stringify({lists:entries})
    }
    if (['search','detail','playlist'].includes(input.op)) {
        const result = input.op === 'search' ? await plugin.search(input.query,input.page,'music')
            : input.op === 'detail' ? await plugin.getTopListDetail(input.item.item,input.page)
            : await plugin.importPlaylist(input.query)
        const rows = Array.isArray(result) ? result : result.musicList || result.data
        if (!Array.isArray(rows)) throw Error('Missing tracks')
        // Some providers return hundreds of items at once. Stay below the IPC limit
        // without skipping the rest of the same provider page.
        const start = input.offset || 0
        let chars = 0, end = start
        while (end < rows.length && end - start < 100) {
            const n = JSON.stringify(rows[end] ?? null).length
            if (chars+n > 80000 && end>start) break
            chars += n
            end++
        }
        const offset = end < rows.length ? end : 0
        return JSON.stringify({tracks:rows.slice(start,end),offset,
            more:!!offset || (input.op !== 'playlist' && result.isEnd === false && rows.length>0)})
    }
    const item = input.item
    const order = ['super','high','standard','low']
    const supported = order.filter(k => item.qualities?.[k])
    if (input.quality && supported.length && !supported.includes(input.quality)) return JSON.stringify({error:'quality'})
    const q = input.quality || supported[0] || 'standard'
    const resolve = typeof plugin.getMediaSource === 'function'
    const r = resolve ? await plugin.getMediaSource(item, q) : item.qualities?.[q] || item
    if (r?.headers && Object.keys(r.headers).length) return JSON.stringify({error:'headers'})
    const url = typeof r === 'string' ? r : r?.url || (!resolve && item.url)
    return JSON.stringify(url ? {url} : {error:'unavailable'})
})
