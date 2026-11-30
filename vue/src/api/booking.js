import request from '../utils/request.js'

let csrfToken = ''

async function unwrap(operation) {
  try {
    const response = await operation
    if (response?.code !== '0') {
      const problem = new Error(response?.msg || 'The request could not be completed.')
      problem.status = Number(response?.code) || undefined
      throw problem
    }
    return response.data
  } catch (error) {
    const message = error.response?.data?.msg || error.message || 'Could not complete the request.'
    const problem = new Error(message)
    problem.status = error.response?.status || error.status
    if (problem.status === 401) csrfToken = ''
    throw problem
  }
}

export function clearBookingSessionToken() {
  csrfToken = ''
}

export async function loadBookingSession() {
  const data = await unwrap(request.get('/bookings/session'))
  csrfToken = data?.csrfToken || ''
  return data
}

async function write(method, url, data) {
  if (!csrfToken) await loadBookingSession()
  try {
    return await unwrap(request({
      method,
      url,
      data,
      headers: { 'X-CSRF-Token': csrfToken },
    }))
  } catch (error) {
    if (error.status === 403 && csrfToken) {
      const prev = csrfToken
      csrfToken = ''
      try {
        await loadBookingSession()
      } catch {
        csrfToken = prev
        throw error
      }
      if (csrfToken && csrfToken !== prev) {
        return unwrap(request({
          method,
          url,
          data,
          headers: { 'X-CSRF-Token': csrfToken },
        }))
      }
    }
    throw error
  }
}

export const getMyCredit = () => unwrap(request.get('/bookings/credit'))
export const listRooms = () => unwrap(request.get('/bookings/rooms'))
export const getAvailability = params => unwrap(request.get('/bookings/availability', { params }))
export const listMyBookings = params => unwrap(request.get('/bookings/mine', { params }))
export const clearMyBookingHistory = () => write('post', '/bookings/mine/clear-history')
export const createBooking = data => write('post', '/bookings', data)
export const cancelBooking = bookingId => write('post', `/bookings/${encodeURIComponent(bookingId)}/cancel`)
export const checkInBooking = bookingId => write('post', `/bookings/${encodeURIComponent(bookingId)}/check-in`)
export const tempLeaveBooking = bookingId => write('post', `/bookings/${encodeURIComponent(bookingId)}/temp-leave`)
export const checkOutBooking = bookingId => write('post', `/bookings/${encodeURIComponent(bookingId)}/check-out`)
export const reportSeatFault = (seatId, data) => write('post', `/bookings/seats/${encodeURIComponent(seatId)}/report-fault`, data)

export const listMyWaitlist = () => unwrap(request.get('/bookings/waitlist/mine'))
export const joinWaitlist = data => write('post', '/bookings/waitlist', data)
export const leaveWaitlist = waitlistId => write('delete', `/bookings/waitlist/${encodeURIComponent(waitlistId)}`)

export const adminGetAnalytics = () => unwrap(request.get('/bookings/admin/analytics'))
export const adminListBookings = params => unwrap(request.get('/bookings/admin/bookings', { params }))
export const adminCancelBooking = (bookingId, data) => write('post', `/bookings/admin/bookings/${encodeURIComponent(bookingId)}/cancel`, data)
export const adminMarkViolation = (bookingId, data) => write('post', `/bookings/admin/bookings/${encodeURIComponent(bookingId)}/violation`, data)
export const adminListRooms = () => unwrap(request.get('/bookings/admin/rooms'))
export const adminCreateRoom = data => write('post', '/bookings/admin/rooms', data)
export const adminUpdateRoom = (roomId, data) => write('put', `/bookings/admin/rooms/${encodeURIComponent(roomId)}`, data)
export const adminListRoomSeats = roomId => unwrap(request.get(`/bookings/admin/rooms/${encodeURIComponent(roomId)}/seats`))
export const adminAddSeat = (roomId, data) => write('post', `/bookings/admin/rooms/${encodeURIComponent(roomId)}/seats`, data)
export const adminUpdateSeat = (seatId, data) => write('put', `/bookings/admin/seats/${encodeURIComponent(seatId)}`, data)
export const adminRemoveSeat = seatId => write('delete', `/bookings/admin/seats/${encodeURIComponent(seatId)}`)
export const adminGetRules = () => unwrap(request.get('/bookings/admin/rules'))
export const adminUpdateRules = data => write('put', '/bookings/admin/rules', data)
export const adminListCredits = () => unwrap(request.get('/bookings/admin/credits'))
export const adminAdjustCredit = data => write('post', '/bookings/admin/credits/adjust', data)
export const adminListFaults = params => unwrap(request.get('/bookings/admin/faults', { params }))
export const adminStartFault = (faultId, lockSeat = false) =>
  write('post', `/bookings/admin/faults/${encodeURIComponent(faultId)}/start?lockSeat=${lockSeat ? 'true' : 'false'}`)
export const adminResolveFault = (faultId, data) =>
  write('post', `/bookings/admin/faults/${encodeURIComponent(faultId)}/resolve`, data)
