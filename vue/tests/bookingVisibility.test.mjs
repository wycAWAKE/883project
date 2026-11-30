import test from 'node:test'
import assert from 'node:assert/strict'
import { bookingVisibilityKey, filterVisibleBookings, hideBookingIds, readHiddenBookingIds } from '../src/utils/bookingVisibility.js'

function storage() {
  const values = new Map()
  return {
    getItem: key => values.get(key) ?? null,
    setItem: (key, value) => values.set(key, value),
  }
}

test('clearing history hides completed, no-show, and cancelled records while keeping active lifecycle bookings visible', () => {
  const cache = storage()
  const key = bookingVisibilityKey('stu', 'Student 1')
  const history = [
    { bookingId: 16, status: 'TEMP_LEAVE' },
    { bookingId: 15, status: 'CHECKED_IN' },
    { bookingId: 14, status: 'BOOKED' },
    { bookingId: 13, status: 'CANCELLED' },
    { bookingId: 12, status: 'NO_SHOW' },
    { bookingId: 11, status: 'COMPLETED' },
  ]
  const hidden = hideBookingIds(cache, key, history, new Set(['14', '15', '13']))

  assert.deepEqual([...readHiddenBookingIds(cache, key)], ['13', '12', '11'])
  assert.deepEqual(filterVisibleBookings(history, hidden), [history[0], history[1], history[2]])
  assert.deepEqual(filterVisibleBookings(history, readHiddenBookingIds(cache, key)), [history[0], history[1], history[2]])
})

test('visibility preferences are isolated by role and account primary key', () => {
  assert.notEqual(bookingVisibilityKey('stu', 'student1'), bookingVisibilityKey('stu', 'student2'))
  assert.notEqual(bookingVisibilityKey('stu', 'alex'), bookingVisibilityKey('admin', 'alex'))
  assert.equal(bookingVisibilityKey('unknown', 'alex'), null)
  assert.equal(bookingVisibilityKey('stu', '   '), null)
})

test('an earlier hidden ID can never hide an active booking and malformed storage is ignored', () => {
  const brokenStorage = { getItem: () => '{bad json', setItem: () => { throw new Error('storage unavailable') } }
  const key = bookingVisibilityKey('stu', 'student1')
  assert.deepEqual([...readHiddenBookingIds(brokenStorage, key)], [])
  assert.deepEqual([...hideBookingIds(brokenStorage, key, [{ bookingId: 1, status: 'BOOKED' }])], [])
  const staleHiddenIds = new Set(['1'])
  assert.deepEqual(filterVisibleBookings([{ bookingId: 1, status: 'BOOKED' }], staleHiddenIds), [{ bookingId: 1, status: 'BOOKED' }])
})
