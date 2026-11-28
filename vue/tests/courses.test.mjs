import test from 'node:test'
import assert from 'node:assert/strict'
import { createCourseModel } from '../src/utils/courseModel.js'
import { readFileSync } from 'node:fs'

test('recommendation selector no longer contains automatic fallback wording', () => {
  const source = readFileSync(new URL('../src/views/modules/CourseModule.vue', import.meta.url), 'utf8')
  assert.doesNotMatch(source, /automatic offline fallback/i)
  assert.match(source, /Original offline algorithm/)
})

const deferred = () => {
  let resolve
  const promise = new Promise((r) => {
    resolve = r
  })
  return { promise, resolve }
}
const ok = (data) => ({ code: '0', data })

test('assisted response displays fallback status even when no results exist', async () => {
  const model = createCourseModel({
    recommend: async () =>
      ok({ results: [], mode: 'FALLBACK', message: 'Use English keywords.', model: null }),
  })
  await model.submit({ interests: '人工智能' })
  assert.equal(model.state.status, 'empty')
  assert.equal(model.state.mode, 'FALLBACK')
  assert.equal(model.state.modeMessage, 'Use English keywords.')
  assert.deepEqual(model.state.results, [])
})

test('baseline results clear metadata from previous assisted request', async () => {
  let calls = 0
  const model = createCourseModel({
    recommend: async () =>
      ok(
        ++calls === 1
          ? { results: ['A'], mode: 'LLM_ASSISTED', message: 'AI', model: 'test' }
          : ['B'],
      ),
  })
  await model.submit({})
  assert.equal(model.state.mode, 'LLM_ASSISTED')
  await model.submit({})
  assert.equal(model.state.mode, 'BASELINE')
  assert.deepEqual(model.state.results, ['B'])
})
test('latest query wins, earlier response cannot overwrite results or loading', async () => {
  const a = deferred(),
    b = deferred()
  let count = 0
  const model = createCourseModel({ recommend: () => (++count === 1 ? a.promise : b.promise) })
  const first = model.submit({ interests: 'old' })
  const second = model.submit({ interests: 'new' })
  b.resolve(ok(['new']))
  await second
  a.resolve(ok(['old']))
  await first
  assert.deepEqual(model.state.results, ['new'])
  assert.equal(model.state.loading, false)
})
test('dispose cancels work and ignores a late response', async () => {
  const pending = deferred()
  let signal
  const model = createCourseModel({
    recommend: (body, options) => {
      signal = options.signal
      return pending.promise
    },
  })
  const run = model.submit({ interests: 'python' })
  model.dispose()
  assert.equal(signal.aborted, true)
  pending.resolve(ok(['late']))
  await run
  assert.deepEqual(model.state.results, [])
})
test('empty, expired, forbidden and network failures are explicit', async () => {
  const empty = createCourseModel({ recommend: async () => ok([]) })
  await empty.submit({})
  assert.equal(empty.state.status, 'empty')
  for (const [status, expected] of [
    [401, 'expired'],
    [403, 'denied'],
    [500, 'error'],
  ]) {
    const model = createCourseModel({
      recommend: async () => {
        throw { response: { status } }
      },
    })
    await model.submit({})
    assert.equal(model.state.status, expected)
    assert.ok(model.state.error)
  }
})
test('failed/late initialization cannot publish personal data after disposal', async () => {
  const p = deferred()
  const model = createCourseModel({
    me: () => p.promise,
    catalog: async () => ok([]),
    history: async () => ok([]),
  })
  const run = model.load()
  model.dispose()
  p.resolve(ok({ studentUsername: 'late' }))
  await run
  assert.equal(model.state.me, null)
})
test('load uses authenticated profile, and recommendation refreshes history', async () => {
  let histories = 0
  const model = createCourseModel({
    me: async () => ok({ csrfToken: 'session-only' }),
    catalog: async () => ok(['course']),
    history: async () => ok([++histories]),
    recommend: async (_, options) => {
      assert.equal(options.csrfToken, 'session-only')
      return ok(['result'])
    },
  })
  await model.load()
  await model.submit({ interests: 'python' })
  assert.deepEqual(model.state.history, [2])
  assert.deepEqual(model.state.catalog, ['course'])
})
