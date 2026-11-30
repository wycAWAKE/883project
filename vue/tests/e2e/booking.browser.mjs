// Isolated M3 UI regression. Every /api request is fulfilled in this browser context.
// Run against Vite with M3_BROWSER_BASE_URL (default http://localhost:8080).
// Use M3_PLAYWRIGHT_MODULE to point at a preinstalled Playwright index.mjs.
import assert from 'node:assert/strict'
import { mkdir, writeFile } from 'node:fs/promises'
import { resolve } from 'node:path'
import { pathToFileURL } from 'node:url'

const playwright = process.env.M3_PLAYWRIGHT_MODULE
  ? await import(pathToFileURL(resolve(process.env.M3_PLAYWRIGHT_MODULE)).href)
  : await import('playwright')
const base = (process.env.M3_BROWSER_BASE_URL || 'http://localhost:8080').replace(/\/$/, '')
const output = resolve(process.env.M3_BROWSER_OUTPUT || '../report-screenshots/m3-fixes')
await mkdir(output, { recursive: true })
const browser = await playwright.chromium.launch({
  channel: process.env.M3_BROWSER_CHANNEL || 'msedge', headless: true,
})
const checks = [], errors = [], unexpectedApi = [], writes = []
const username = 'm3_browser_fixture'
const csrfToken = 'm3-browser-csrf'
const timeSlots = Array.from({ length: 14 }, (_, index) =>
  `${String(index + 8).padStart(2, '0')}:00-${String(index + 9).padStart(2, '0')}:00`)
const todayParts = Object.fromEntries(new Intl.DateTimeFormat('en-CA', {
  timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit',
}).formatToParts(new Date()).map(part => [part.type, part.value]))
const tomorrow = new Date(Date.UTC(Number(todayParts.year), Number(todayParts.month) - 1, Number(todayParts.day) + 1))
const selectedDate = tomorrow.toISOString().slice(0, 10)
const rooms = [
  { roomId: 101, roomCode: 'ENG-201', roomName: 'Engineering Room 201', capacity: 12 },
  { roomId: 202, roomCode: 'SEM-302', roomName: 'Seminar Room 302', capacity: 8 },
]
const records = [
  ...Array.from({ length: 4 }, (_, index) => ({
    bookingId: 1001 + index, roomId: 101, roomCode: rooms[0].roomCode, roomName: rooms[0].roomName,
    date: selectedDate, timeSlot: timeSlots[index], status: 'BOOKED', cancellable: true,
    createdAt: `2026-01-${String(20 - index).padStart(2, '0')}T10:00:00`,
  })),
  ...Array.from({ length: 2 }, (_, index) => ({
    bookingId: 1101 + index, roomId: 101, roomCode: rooms[0].roomCode, roomName: rooms[0].roomName,
    date: selectedDate, timeSlot: timeSlots[index + 8], status: 'CANCELLED', cancellable: false,
    createdAt: `2026-01-${String(10 - index).padStart(2, '0')}T10:00:00`,
  })),
]
let nextId = 2001, availabilityReads = 0, mineReads = 0
let holdNextBooking = false, releasePendingBooking, rejectNextBooking = false
let failNextMine = false, failNextAvailability = false
const context = await browser.newContext({ viewport: { width: 1470, height: 930 }, timezoneId: 'Asia/Shanghai' })
await context.addInitScript(({ username }) => {
  const keys = [
    `smartcampus:m3:hidden-bookings:${encodeURIComponent(username)}`,
    `smartcampus:m3:hidden-bookings:v2:stu:${encodeURIComponent(username)}`,
  ]
  for (const key of keys) if (!localStorage.getItem(key)) localStorage.setItem(key, JSON.stringify(['1001', '1101']))
}, { username })
await context.route('**/api/**', async route => {
  const req = route.request(), url = new URL(req.url()), path = url.pathname.slice(4)
  const method = req.method()
  const send = data => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ code: '0', data }) })
  if (path === '/main/loadIdentity' && method === 'GET') return send('stu')
  if (path === '/main/loadUserInfo' && method === 'GET') return send({ username, name: 'M3 Browser Fixture', id: 701, accountId: `stu:${username}` })
  if (path === '/bookings/session' && method === 'GET') {
    return send({ accountId: `stu:${username}`, role: 'stu', username, csrfToken, dailyLimit: 4, maxActiveBookings: 10, credit: { score: 100, violationCount: 0, isBanned: false, logs: [] } })
  }
  if (path === '/bookings/credit' && method === 'GET') {
    return send({ accountId: `stu:${username}`, score: 100, violationCount: 0, isBanned: false, logs: [] })
  }
  if (path === '/bookings/waitlist/mine' && method === 'GET') {
    return send([])
  }
  if (path === '/bookings/rooms' && method === 'GET') return send(rooms)
  if (path === '/bookings/mine' && method === 'GET') {
    mineReads += 1
    if (failNextMine) {
      failNextMine = false
      return route.fulfill({ status: 503, contentType: 'application/json', body: JSON.stringify({ code: '-1', msg: 'Simulated booking list refresh failure.' }) })
    }
    const statusFilter = url.searchParams.get('status')
    const page = Number(url.searchParams.get('page') || 1)
    const pageSize = Number(url.searchParams.get('pageSize') || 8)
    const visibleRecords = records.filter(r => !r.archived)
    const filtered = statusFilter === 'ACTIVE'
      ? visibleRecords.filter(r => ['BOOKED', 'CHECKED_IN', 'TEMP_LEAVE'].includes(r.status))
      : statusFilter === 'HISTORY'
        ? visibleRecords.filter(r => ['COMPLETED', 'CANCELLED', 'NO_SHOW'].includes(r.status))
        : (statusFilter ? visibleRecords.filter(r => r.status === statusFilter) : visibleRecords)
    const sorted = [...filtered].sort((a, b) => Date.parse(b.createdAt) - Date.parse(a.createdAt) || b.bookingId - a.bookingId)
    const activeCnt = visibleRecords.filter(r => ['BOOKED', 'CHECKED_IN', 'TEMP_LEAVE'].includes(r.status)).length
    const historyCnt = visibleRecords.filter(r => ['COMPLETED', 'CANCELLED', 'NO_SHOW'].includes(r.status)).length
    return send({
      records: sorted.slice((page - 1) * pageSize, page * pageSize).map(record => ({ ...record })),
      total: filtered.length,
      page,
      pageSize,
      summary: {
        all: visibleRecords.length,
        active: activeCnt,
        history: historyCnt,
        booked: visibleRecords.filter(r => r.status === 'BOOKED').length,
        completed: visibleRecords.filter(r => r.status === 'COMPLETED').length,
        cancelled: visibleRecords.filter(r => r.status === 'CANCELLED').length,
      },
    })
  }
  if (path === '/bookings/mine/clear-history' && method === 'POST') {
    assert.equal(req.headers()['x-csrf-token'], csrfToken, 'Missing CSRF token on clear-history.')
    let cleared = 0
    for (const r of records) {
      if (!r.archived && ['COMPLETED', 'CANCELLED', 'NO_SHOW'].includes(r.status)) {
        r.archived = true
        cleared += 1
      }
    }
    return send({ cleared })
  }
  if (path === '/bookings/availability' && method === 'GET') {
    availabilityReads += 1
    if (failNextAvailability) {
      failNextAvailability = false
      return route.fulfill({ status: 503, contentType: 'application/json', body: JSON.stringify({ code: '-1', msg: 'Simulated availability refresh failure.' }) })
    }
    const reqRoomId = url.searchParams.get('roomId')
    const reqDate = url.searchParams.get('date')
    const matching = records.filter(record => record.status === 'BOOKED' &&
      String(record.roomId) === reqRoomId && record.date === reqDate)
    return send({
      timeSlots,
      bookedSlots: matching.map(r => ({ time_slot: r.timeSlot, timeSlot: r.timeSlot, isMine: true })),
      unavailableSlots: [],
      myBookedSlots: matching.map(r => r.timeSlot),
      userBusySlots: [],
      dailyUsed: matching.length,
      dailyLimit: 4,
      seats: [],
      slotOccupancy: {},
      seatCounts: { totalSeats: 0, availableSeats: 0, freeBySlot: {} },
    })
  }
  if (path === '/bookings' && method === 'POST') {
    assert.equal(req.headers()['x-csrf-token'], csrfToken, 'Missing CSRF token on booking creation.')
    const body = req.postDataJSON()
    writes.push({ method, path, body })
    if (holdNextBooking) {
      holdNextBooking = false
      await new Promise(done => { releasePendingBooking = done })
      releasePendingBooking = undefined
    }
    if (rejectNextBooking) {
      rejectNextBooking = false
      return route.fulfill({ status: 409, contentType: 'application/json', body: JSON.stringify({ code: '409', msg: 'Simulated booking conflict.' }) })
    }
    assert.equal(String(body.roomId), '202', 'Booking must use the selected room.')
    assert.equal(body.date, selectedDate, 'Booking must use the selected date.')
    assert.equal(records.some(record => record.status === 'BOOKED' && String(record.roomId) === String(body.roomId) &&
      record.date === body.date && record.timeSlot === body.timeSlot), false, 'Mock must not accept a duplicate booking.')
    const record = {
      ...body,
      bookingId: nextId++,
      roomId: Number(body.roomId),
      roomCode: rooms[1].roomCode,
      roomName: rooms[1].roomName,
      status: 'BOOKED',
      cancellable: true,
      createdAt: new Date().toISOString(),
    }
    records.push(record)
    return send({ ...record })
  }
  const cancellation = path.match(/^\/bookings\/(\d+)\/cancel$/)
  if (cancellation && method === 'POST') {
    assert.equal(req.headers()['x-csrf-token'], csrfToken, 'Missing CSRF token on booking cancellation.')
    writes.push({ method, path })
    const record = records.find(record => record.bookingId === Number(cancellation[1]))
    assert.ok(record && record.status === 'BOOKED', 'Cancellation must target an active fixture booking.')
    record.status = 'CANCELLED'
    record.cancellable = false
    return send(null)
  }
  unexpectedApi.push(`${method} ${path}`)
  return route.fulfill({ status: 500, contentType: 'application/json', body: JSON.stringify({ code: '-1', msg: 'Unexpected API in isolated M3 browser test.' }) })
})
const page = await context.newPage()
page.on('pageerror', error => errors.push(error.message))
const slots = page.locator('.slots'), bookings = page.locator('.booking-list')
const roomSelect = page.locator('.filters select'), dateInput = page.locator('.filters input[type="date"]')
const slotRow = value => page.locator('.slot-row').filter({ has: page.getByText(value, { exact: true }) })
const poll = async (condition, message) => {
  for (let attempt = 0; attempt < 100; attempt += 1) {
    if (await condition()) return
    await new Promise(done => setTimeout(done, 50))
  }
  throw new Error(message)
}
const scrollPosition = () => slots.evaluate(element => element.scrollTop)
const assertWorkingState = async (before, label) => {
  assert.equal(await roomSelect.inputValue(), '202', `${label}: selected room changed.`)
  assert.equal(await dateInput.inputValue(), selectedDate, `${label}: selected date changed.`)
  assert.equal(await page.locator('.slot-row').count(), 14, `${label}: some time slots disappeared.`)
  const after = await scrollPosition()
  assert.ok(Math.abs(after - before) <= 3, `${label}: time-slot scroll position changed (before=${before}, after=${after}).`)
}
const mutateAndWait = async action => {
  const previousAvailability = availabilityReads, previousMine = mineReads
  await action()
  await poll(async () => availabilityReads > previousAvailability && mineReads > previousMine &&
    await page.getByRole('status').isVisible() && !(await page.locator('.cancel:disabled').count()),
  'Mutation did not finish refreshing availability and My bookings.')
  await page.evaluate(() => new Promise(done => requestAnimationFrame(() => requestAnimationFrame(done))))
}
try {
  await page.goto(`${base}/bookings`)
  await page.getByRole('heading', { name: 'Room Booking', exact: true }).waitFor()
  await poll(async () => await page.locator('.slot-row').count() === 14 && mineReads > 0, 'Expected all 14 time slots on initial render.')
  assert.equal(await bookings.locator('.status.booked').count(), 4, 'Legacy hidden IDs concealed an active booking.')
  checks.push('All 14 slots render immediately; legacy hidden IDs cannot hide active bookings.')

  await roomSelect.selectOption('202')
  await dateInput.fill(selectedDate)
  await dateInput.dispatchEvent('change')
  await poll(async () => await page.locator('.slot-row').count() === 14 &&
    await slotRow('20:00-21:00').getByRole('button').isEnabled(), 'Selected room/date availability did not load.')
  await slots.hover()
  await page.mouse.wheel(0, 1200)
  await poll(async () => await scrollPosition() > 100, 'Mouse wheel did not scroll the default time-slot list.')
  await slotRow('20:00-21:00').getByRole('button').waitFor({ state: 'visible' })
  const beforeFirst = await scrollPosition()
  const originalSlotPanel = await slots.elementHandle()
  holdNextBooking = true
  await mutateAndWait(async () => {
    await slotRow('20:00-21:00').getByRole('button').click()
    await poll(() => Boolean(releasePendingBooking), 'The mocked booking request was not received.')
    assert.equal(await originalSlotPanel.evaluate(element => element.isConnected), true, 'Pending booking removed the slot panel.')
    assert.equal(await slots.evaluate((element, original) => element === original, originalSlotPanel), true, 'Pending booking rebuilt the slot panel.')
    assert.ok(Math.abs(await scrollPosition() - beforeFirst) <= 3, 'Pending booking reset the slot scroll position.')
    releasePendingBooking()
  })
  await assertWorkingState(beforeFirst, 'First booking')
  assert.equal(await slotRow('20:00-21:00').getByRole('button').isDisabled(), true)
  checks.push('Mouse wheel reaches late slots; booking preserves room/date and scroll offset.')

  await slots.hover()
  await page.mouse.wheel(0, 150)
  await page.evaluate(() => new Promise(done => requestAnimationFrame(() => requestAnimationFrame(done))))
  const beforeSecond = await scrollPosition()
  await mutateAndWait(() => slotRow('21:00-22:00').getByRole('button').click())
  await assertWorkingState(beforeSecond, 'Second consecutive booking')
  assert.equal(await slotRow('21:00-22:00').getByRole('button').isDisabled(), true)

  const bookedRow = bookings.locator('li').filter({ hasText: rooms[1].roomName }).filter({ hasText: '20:00-21:00' })
  const beforeCancel = await scrollPosition()
  await bookedRow.getByRole('button', { name: 'Cancel', exact: true }).click()
  await page.getByRole('alertdialog').waitFor()
  await mutateAndWait(() => page.getByRole('button', { name: 'Confirm cancellation', exact: true }).click())
  await assertWorkingState(beforeCancel, 'Cancellation')
  assert.equal(await slotRow('20:00-21:00').getByRole('button').isEnabled(), true)
  assert.equal(await bookedRow.locator('.status.cancelled').count(), 1)
  checks.push('Cancel confirmation modal releases the slot while preserving room/date and scroll position.')
  await page.screenshot({ path: resolve(output, 'desktop-continuous-booking.png'), fullPage: true })

  const beforeFailure = await scrollPosition(), readsBeforeFailure = availabilityReads
  rejectNextBooking = true
  await slotRow('20:00-21:00').getByRole('button').click()
  await page.getByRole('alert').filter({ hasText: 'Simulated booking conflict.' }).waitFor()
  await poll(async () => availabilityReads > readsBeforeFailure && await slotRow('20:00-21:00').getByRole('button').isEnabled(), 'Failed booking did not recover availability.')
  await page.evaluate(() => new Promise(done => requestAnimationFrame(() => requestAnimationFrame(done))))
  await assertWorkingState(beforeFailure, 'Failed booking recovery')

  await slots.hover()
  await page.mouse.wheel(0, 120)
  await page.evaluate(() => new Promise(done => requestAnimationFrame(() => requestAnimationFrame(done))))
  const beforeRefreshFailure = await scrollPosition()
  failNextMine = true
  failNextAvailability = true
  await mutateAndWait(() => slotRow('19:00-20:00').getByRole('button').click())
  await page.getByRole('alert').filter({ hasText: /Simulated .* refresh failure\./ }).waitFor()
  await assertWorkingState(beforeRefreshFailure, 'Successful booking with failed refresh')
  const unrefreshedRow = bookings.locator('li').filter({ hasText: rooms[1].roomName }).filter({ hasText: '19:00-20:00' })
  assert.equal(await unrefreshedRow.locator('.status.booked').count(), 1, 'A successful booking disappeared when its list refresh failed.')
  assert.equal(await unrefreshedRow.getByRole('button', { name: 'Cancel', exact: true }).isEnabled(), true)
  assert.equal(await slotRow('19:00-20:00').getByRole('button').isDisabled(), true)
  await page.screenshot({ path: resolve(output, 'desktop-refresh-failure.png'), fullPage: true })

  const beforeRecoveryCancel = await scrollPosition()
  await unrefreshedRow.getByRole('button', { name: 'Cancel', exact: true }).click()
  await page.getByRole('alertdialog').waitFor()
  await mutateAndWait(() => page.getByRole('button', { name: 'Confirm cancellation', exact: true }).click())
  await assertWorkingState(beforeRecoveryCancel, 'Cancellation after failed refresh')
  assert.equal(await slotRow('19:00-20:00').getByRole('button').isEnabled(), true)

  const activeCount = records.filter(record => record.status === 'BOOKED').length
  await page.locator('.clear-bookings').click()
  await poll(async () => await bookings.locator('.status.cancelled').count() === 0, 'Clear did not hide cancelled history.')
  assert.equal(await bookings.locator('.status.booked').count(), activeCount, 'Clear concealed active bookings.')
  assert.equal(await bookings.getByRole('button', { name: 'Cancel', exact: true }).count(), activeCount)
  await page.screenshot({ path: resolve(output, 'desktop-cleared-history.png'), fullPage: true })

  await page.evaluate(({ username, activeIds }) => {
    const keys = Object.keys(localStorage).filter(key => key.startsWith('smartcampus:m3:hidden-bookings:'))
    keys.push(`smartcampus:m3:hidden-bookings:${encodeURIComponent(username)}`)
    for (const key of new Set(keys)) {
      const existing = JSON.parse(localStorage.getItem(key) || '[]')
      localStorage.setItem(key, JSON.stringify([...new Set([...existing, ...activeIds])]))
    }
  }, { username, activeIds: records.filter(record => record.status === 'BOOKED').map(record => String(record.bookingId)) })
  await page.reload()
  await poll(async () => await page.locator('.slot-row').count() === 14, 'Reloaded booking page did not load.')
  assert.equal(await bookings.locator('.status.booked').count(), activeCount)
  assert.equal(await bookings.locator('.status.cancelled').count(), 0)

  await page.setViewportSize({ width: 390, height: 844 })
  await poll(async () => await slots.evaluate(element => element.clientHeight > 0), 'Mobile time-slot panel has no usable height.')
  assert.equal(await page.locator('.booking-page').evaluate(element => element.scrollWidth <= element.clientWidth + 1), true)
  await slots.hover()
  await page.mouse.wheel(0, 1200)
  await poll(async () => await scrollPosition() > 0, 'Mobile time-slot list cannot scroll.')
  await page.screenshot({ path: resolve(output, 'mobile-scrollable-slots.png'), fullPage: true })

  assert.deepEqual(unexpectedApi, [], 'Test attempted an unmocked API request.')
  assert.deepEqual(errors, [], 'Uncaught browser exceptions occurred.')
  assert.equal(writes.length, 6)
  const result = { passed: true, base, checks, mockedWrites: writes }
  await writeFile(resolve(output, 'browser-results.json'), JSON.stringify(result, null, 2) + '\n')
  console.log(JSON.stringify(result, null, 2))
} catch (error) {
  await page.screenshot({ path: resolve(output, 'failure.png'), fullPage: true }).catch(() => {})
  await writeFile(resolve(output, 'browser-results.json'), JSON.stringify({ passed: false, checks, error: error.stack, unexpectedApi, errors, mockedWrites: writes }, null, 2) + '\n')
  throw error
} finally {
  releasePendingBooking?.()
  await browser.close()
}
