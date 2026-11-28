import request from '../utils/request.js'
export const courseApi = {
  me: (options) => request.get('/courses/me', options),
  catalog: (options) => request.get('/courses/catalog', options),
  history: (options) => request.get('/courses/history', options),
  recommend: ({ mode, ...body }, { signal, csrfToken }) =>
    request.post(
      mode === 'assisted' ? '/courses/recommendations/assisted' : '/courses/recommendations',
      body,
      { signal, timeout: mode === 'assisted' ? 20000 : 5000, headers: { 'X-M2-CSRF': csrfToken } },
    ),
}
