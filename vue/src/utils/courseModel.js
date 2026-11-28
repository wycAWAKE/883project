export function createCourseModel(api, wrap = (x) => x) {
  const state = wrap({
    me: null,
    catalog: [],
    history: [],
    results: [],
    mode: '',
    modeMessage: '',
    model: '',
    loading: false,
    status: 'initial',
    error: '',
    historyError: '',
  })
  // 请求编号用于忽略过期响应，防止较早的查询覆盖最新结果。
  let generation = 0,
    controller,
    disposed = false
  const begin = () => {
    controller?.abort()
    controller = new AbortController()
    state.loading = true
    state.error = ''
    return ++generation
  }
  const current = (id) => !disposed && generation === id
  const unwrap = (r) => {
    if (r.code !== '0') throw new Error(r.msg)
    return r.data
  }
  function failure(e) {
    const code = e.response?.status
    state.status = code === 401 ? 'expired' : code === 403 ? 'denied' : 'error'
    state.error =
      code === 401
        ? 'Your session expired. Please sign in again.'
        : code === 403
          ? 'Access denied or security token expired. Reload to retry.'
          : 'Course service is unavailable. Please retry.'
    if ([401, 403].includes(code)) {
      state.me = null
      state.history = []
      state.results = []
      state.mode = ''
      state.modeMessage = ''
      state.model = ''
    }
  }
  return {
    state,
    async load() {
      const id = begin(),
        options = { signal: controller.signal }
      try {
        const responses = await Promise.all([
          api.me(options),
          api.catalog(options),
          api.history(options),
        ])
        if (!current(id)) return
        const [me, catalog, history] = responses.map(unwrap)
        Object.assign(state, { me, catalog, history, status: 'ready' })
      } catch (e) {
        if (current(id)) failure(e)
      } finally {
        if (current(id)) state.loading = false
      }
    },
    async submit(body) {
      const id = begin(),
        options = { signal: controller.signal, csrfToken: state.me?.csrfToken }
      state.results = []
      state.historyError = ''
      state.mode = ''
      state.modeMessage = ''
      state.model = ''
      try {
        const response = await api.recommend(body, options)
        if (!current(id)) return
        const data = unwrap(response)
        state.results = Array.isArray(data) ? data : data.results
        state.mode = Array.isArray(data) ? 'BASELINE' : data.mode
        state.modeMessage = Array.isArray(data)
          ? 'Original offline TF-IDF algorithm.'
          : data.message
        state.model = Array.isArray(data) ? '' : data.model
        state.status = state.results.length ? 'success' : 'empty'
        if (api.history) {
          try {
            const history = unwrap(await api.history(options))
            if (current(id)) state.history = history
          } catch (e) {
            if (current(id)) {
              if ([401, 403].includes(e.response?.status)) failure(e)
              else state.historyError = 'Recommendations saved; history could not be refreshed.'
            }
          }
        }
      } catch (e) {
        if (current(id)) failure(e)
      } finally {
        if (current(id)) state.loading = false
      }
    },
    dispose() {
      disposed = true
      generation++
      controller?.abort()
      state.me = null
      state.history = []
      state.results = []
      state.mode = ''
      state.modeMessage = ''
      state.model = ''
      state.loading = false
    },
  }
}
