// M3: Only terminal history (completed, cancelled, no-show) may be hidden; active bookings remain visible.
const isHistoryStatus = status => status === 'CANCELLED' || status === 'COMPLETED' || status === 'NO_SHOW'

export function bookingVisibilityKey(identity, username) {
  if (!['stu', 'dormManager', 'admin'].includes(identity) || typeof username !== 'string' || !username.trim()) return null
  return `smartcampus:m3:hidden-bookings:v2:${encodeURIComponent(identity)}:${encodeURIComponent(username)}`
}

export function readHiddenBookingIds(storage, key) {
  if (!key) return new Set()
  try {
    const parsed = JSON.parse(storage.getItem(key) || '[]')
    return new Set(Array.isArray(parsed) ? parsed.map(String) : [])
  } catch {
    return new Set()
  }
}

export function hideBookingIds(storage, key, bookings, existingIds = new Set()) {
  const hiddenIds = new Set(existingIds)
  for (const booking of bookings) {
    if (booking?.bookingId == null) continue
    if (isHistoryStatus(booking.status)) hiddenIds.add(String(booking.bookingId))
    else hiddenIds.delete(String(booking.bookingId))
  }
  if (key) {
    try { storage.setItem(key, JSON.stringify([...hiddenIds])) } catch { /* Keep the current page usable if storage is unavailable. */ }
  }
  return hiddenIds
}

export function filterVisibleBookings(bookings, hiddenIds) {
  return bookings.filter(booking => !isHistoryStatus(booking.status) || !hiddenIds.has(String(booking.bookingId)))
}
