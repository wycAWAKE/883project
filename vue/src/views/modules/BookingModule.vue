<!-- M3: Room booking page implementation. Search for "M3:" to find this feature's additions. -->
<template>
  <section class="booking-page">
    <RouterLink to="/home" class="back-link">← Back to home</RouterLink>
    <header class="heading">
      <div><p class="eyebrow">Facilities / M3</p><h1>Room Booking</h1></div>
      <span class="timezone">Local time · {{ localTime }}</span>
    </header>
    <p v-if="error" class="notice error" role="alert">{{ error }}</p>
    <div class="booking-grid">
      <section class="availability">
        <h2>Find a room</h2>
        <div class="filters">
          <label>Room
            <select v-model="roomId" :disabled="submitting" @change="loadAvailability()">
              <option v-for="room in rooms" :key="room.roomId" :value="String(room.roomId)">{{ room.roomCode }} · {{ room.roomName }}</option>
            </select>
          </label>
          <label>Date
            <input v-model="date" type="date" :min="today" :max="maxDate" :disabled="submitting" @change="loadAvailability()">
          </label>
        </div>
        <div v-if="loading && !slots.length" class="state">Loading availability…</div>
        <div v-else-if="!rooms.length" class="state">No rooms are available.</div>
        <div v-else class="slot-list">
          <div ref="slotList" class="slots" role="region" tabindex="0" aria-label="Fixed time slots" :aria-busy="loading">
            <div v-for="slot in slots" :key="slot" class="slot-row">
            <div><strong>{{ slot }}</strong><span>{{ slotStatus(slot) }}</span></div>
            <button :disabled="isUnavailable(slot) || submitting || loading" @click="book(slot)" :aria-label="`Book ${slot}`">Book</button>
            </div>
          </div>
        </div>
        <p v-if="feedback" class="notice success" role="status">{{ feedback }}</p>
      </section>
      <section class="my-bookings">
        <div class="section-title"><h2>My bookings</h2><button class="clear-bookings" title="Clear cancelled booking history" aria-label="Clear cancelled booking history" :disabled="mineLoading || submitting || !hasCancelledBookings" @click="clearBookingList"><Delete /></button></div>
        <div v-if="!myBookings.length" class="state">You have no bookings yet.</div>
        <div v-else class="booking-list-wrap">
          <ul :class="['booking-list', { expanded: showAllBookings }]">
          <li v-for="booking in visibleBookings" :key="booking.bookingId">
            <div><strong>{{ booking.roomName }}</strong><span>{{ formatDate(booking.date) }} · {{ booking.timeSlot }}</span></div>
            <div class="booking-actions"><span :class="['status', booking.status.toLowerCase()]">{{ booking.status === 'BOOKED' ? 'Booked' : 'Cancelled' }}</span>
              <button v-if="booking.status === 'BOOKED'" class="cancel" :disabled="submitting" @click="cancel(booking.bookingId)">Cancel</button></div>
          </li>
          </ul>
          <button v-if="hasMoreBookingHistory" class="expand-toggle" :aria-expanded="showAllBookings" @click="showAllBookings = !showAllBookings">
            {{ showAllBookings ? 'Show fewer bookings' : `Show all ${myBookings.length} bookings` }}
          </button>
        </div>
      </section>
    </div>
  </section>
</template>

<script setup>
import { computed, nextTick, onMounted, onUnmounted, ref } from 'vue'
import { RouterLink } from 'vue-router'
import { Delete } from '@element-plus/icons-vue'
import request from '../../utils/request.js'
import { bookingVisibilityKey, filterVisibleBookings, hideBookingIds, readHiddenBookingIds } from '../../utils/bookingVisibility.js'
defineProps({ module: { type: Object, required: true } })
// M3: All time slots and active bookings remain reachable by scrolling their panels.
const initialBookingCount = 5
const rooms = ref([]), roomId = ref(''), date = ref(''), slots = ref([]), bookedSlots = ref([]), unavailableSlots = ref([]), myBookings = ref([])
const loading = ref(false), mineLoading = ref(false), submitting = ref(false), error = ref(''), feedback = ref('')
const slotList = ref(null), showAllBookings = ref(false)
// M3: Display the computer's local clock and release the timer when leaving this page.
const localTime = ref(formatLocalTime())
let localTimeTimer, bookingRequestVersion = 0, availabilityRequestVersion = 0
const safeLocalStorage = (() => {
  const fallback = { getItem: () => null, setItem: () => {} }
  if (typeof window === 'undefined') return fallback
  try { return window.localStorage } catch { return fallback }
})()
const bookingAccount = (() => {
  try {
    if (typeof window === 'undefined') return {}
    return { identity: JSON.parse(window.sessionStorage.getItem('identity') || 'null'), username: JSON.parse(window.sessionStorage.getItem('user') || '{}').username }
  } catch { return {} }
})()
const hiddenBookingsKey = bookingVisibilityKey(bookingAccount.identity, bookingAccount.username)
const hiddenBookingIds = ref(readHiddenBookingIds(safeLocalStorage, hiddenBookingsKey))
const collapsedBookings = computed(() => myBookings.value.filter((booking, index) => booking.status === 'BOOKED' || index < initialBookingCount))
const hasMoreBookingHistory = computed(() => collapsedBookings.value.length < myBookings.value.length)
const hasCancelledBookings = computed(() => myBookings.value.some(booking => booking.status === 'CANCELLED'))
const visibleBookings = computed(() => showAllBookings.value ? myBookings.value : collapsedBookings.value)
function formatLocalTime() {
  const now = new Date()
  const pad = value => String(value).padStart(2, '0')
  return `${pad(now.getMonth() + 1)}/${pad(now.getDate())}/${now.getFullYear()} ${pad(now.getHours())}:${pad(now.getMinutes())}:${pad(now.getSeconds())}`
}
const campusDate = () => {
  const parts = new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit' }).formatToParts(new Date())
  const value = Object.fromEntries(parts.map(part => [part.type, part.value]))
  return new Date(Number(value.year), Number(value.month) - 1, Number(value.day))
}
const todayDate = campusDate()
const iso = d => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
const today = iso(todayDate), maxDate = iso(new Date(todayDate.getFullYear(), todayDate.getMonth(), todayDate.getDate() + 30))
date.value = today
const isBooked = slot => bookedSlots.value.some(item => (item.time_slot || item.timeSlot) === slot)
const isPast = slot => unavailableSlots.value.includes(slot)
const isUnavailable = slot => isBooked(slot) || isPast(slot)
const slotStatus = slot => isBooked(slot) ? 'Booked' : isPast(slot) ? 'Unavailable' : 'Available'
const formatDate = value => String(value).slice(0, 10)
function ensureSuccess(response) {
  if (response?.code !== '0') throw new Error(response?.msg || 'The request could not be completed.')
  return response
}
async function loadRooms() {
  try { const res = ensureSuccess(await request.get('/bookings/rooms')); rooms.value = res.data || []; roomId.value = rooms.value[0] ? String(rooms.value[0].roomId) : ''; await loadAvailability() }
  catch (e) { error.value = e.response?.data?.msg || e.message || 'Could not load rooms. Please retry.' }
}
async function loadAvailability({ preservePosition = false, scrollTop: savedScrollTop } = {}) {
  if (!roomId.value || !date.value) return
  const version = ++availabilityRequestVersion
  const scrollTop = savedScrollTop ?? (preservePosition ? slotList.value?.scrollTop || 0 : 0)
  loading.value = true; error.value = ''
  if (!preservePosition) { slots.value = []; bookedSlots.value = []; unavailableSlots.value = [] }
  try {
    const res = ensureSuccess(await request.get('/bookings/availability', { params: { roomId: roomId.value, date: date.value } }))
    if (version !== availabilityRequestVersion) return
    slots.value = res.data.timeSlots; bookedSlots.value = res.data.bookedSlots; unavailableSlots.value = res.data.unavailableSlots || []
  } catch (e) {
    if (version === availabilityRequestVersion) error.value = e.response?.data?.msg || e.message || 'Could not load availability. Please retry.'
  } finally {
    if (version === availabilityRequestVersion) {
      loading.value = false
      await nextTick()
      if (version === availabilityRequestVersion && slotList.value) slotList.value.scrollTop = scrollTop
    }
  }
}
async function loadMine() {
  const version = ++bookingRequestVersion
  mineLoading.value = true
  try {
    const res = ensureSuccess(await request.get('/bookings/mine'))
    if (version !== bookingRequestVersion) return
    hiddenBookingIds.value = new Set([
      ...hiddenBookingIds.value,
      ...readHiddenBookingIds(safeLocalStorage, hiddenBookingsKey),
    ])
    // M3: Sort newest creations first even when an older backend query is still running.
    myBookings.value = filterVisibleBookings(res.data || [], hiddenBookingIds.value).sort((a, b) => {
      const createdDifference = Date.parse(b.createdAt) - Date.parse(a.createdAt)
      return Number.isNaN(createdDifference) || createdDifference === 0
        ? Number(b.bookingId) - Number(a.bookingId)
        : createdDifference
    })
  } catch (e) {
    if (version === bookingRequestVersion) error.value = e.response?.data?.msg || e.message || 'Could not load your bookings.'
  } finally {
    if (version === bookingRequestVersion) mineLoading.value = false
  }
}
// M3: Clear cancelled history only; active bookings must retain their Cancel action.
function clearBookingList() {
  if (mineLoading.value || submitting.value || !hasCancelledBookings.value) return
  bookingRequestVersion += 1
  hiddenBookingIds.value = hideBookingIds(safeLocalStorage, hiddenBookingsKey, myBookings.value, hiddenBookingIds.value)
  myBookings.value = filterVisibleBookings(myBookings.value, hiddenBookingIds.value)
  mineLoading.value = false
  showAllBookings.value = false
  feedback.value = 'Cancelled booking history cleared.'
}
async function book(timeSlot) {
  if (submitting.value || loading.value || isUnavailable(timeSlot)) return
  const scrollTop = slotList.value?.scrollTop || 0
  submitting.value = true; error.value = ''
  try {
    const res = ensureSuccess(await request.post('/bookings', { roomId: roomId.value, date: date.value, timeSlot }))
    // Keep the confirmed booking cancellable even if the subsequent GET fails.
    myBookings.value = [res.data, ...myBookings.value.filter(booking => String(booking.bookingId) !== String(res.data.bookingId))]
    bookedSlots.value = [...bookedSlots.value.filter(booking => (booking.time_slot || booking.timeSlot) !== timeSlot), { timeSlot }]
    feedback.value = 'Booking confirmed.'
    await Promise.all([loadAvailability({ preservePosition: true, scrollTop }), loadMine()])
  } catch (e) {
    feedback.value = ''
    await Promise.all([loadAvailability({ preservePosition: true, scrollTop }), loadMine()])
    error.value = e.response?.data?.msg || e.message || 'Booking failed. Refresh availability and try again.'
  }
  finally { submitting.value = false }
}
async function cancel(bookingId) {
  if (submitting.value) return
  const scrollTop = slotList.value?.scrollTop || 0
  const booking = myBookings.value.find(item => item.bookingId === bookingId)
  submitting.value = true; error.value = ''
  try {
    ensureSuccess(await request.post(`/bookings/${bookingId}/cancel`))
    myBookings.value = filterVisibleBookings(myBookings.value.map(item => item.bookingId === bookingId ? { ...item, status: 'CANCELLED' } : item), hiddenBookingIds.value)
    if (booking && String(booking.roomId) === roomId.value && formatDate(booking.date) === date.value) {
      bookedSlots.value = bookedSlots.value.filter(item => (item.time_slot || item.timeSlot) !== booking.timeSlot)
    }
    feedback.value = 'Booking cancelled and the slot released.'
    await Promise.all([loadAvailability({ preservePosition: true, scrollTop }), loadMine()])
  } catch (e) {
    feedback.value = ''
    await Promise.all([loadAvailability({ preservePosition: true, scrollTop }), loadMine()])
    error.value = e.response?.data?.msg || e.message || 'Cancellation failed. Please refresh and retry.'
  }
  finally { submitting.value = false }
}
onMounted(() => { loadRooms(); loadMine(); localTimeTimer = window.setInterval(() => { localTime.value = formatLocalTime() }, 1000) })
onUnmounted(() => window.clearInterval(localTimeTimer))
</script>

<style scoped>
/* M3: Keep the booking workspace in view and scroll long lists inside their panels. */
.booking-page{height:100%;min-height:0;max-width:1200px;margin:0 auto;padding:24px 32px;color:#1e2938;display:flex;flex-direction:column;overflow:hidden}
.back-link{flex:0 0 auto;color:#526c88;text-decoration:none;font-size:13px}
.heading{flex:0 0 auto;display:flex;align-items:end;justify-content:space-between;margin:18px 0 18px}
.eyebrow{font-size:12px;color:#68788c;margin-bottom:5px}
h1{font-size:27px;line-height:1.3}
h2{font-size:17px;line-height:1.3;margin-bottom:16px}
.timezone{font-size:12px;color:#5f7288}
.booking-grid{flex:1;min-height:0;display:grid;grid-template-columns:minmax(0,1.15fr) minmax(300px,.85fr);gap:32px;border-top:1px solid #dce4eb;padding-top:18px}
.availability,.my-bookings{display:flex;flex-direction:column;min-width:0;min-height:0}
.filters{flex:0 0 auto;display:grid;grid-template-columns:1fr 1fr;gap:14px;margin-bottom:14px}
.filters label{display:grid;gap:7px;font-size:12px;color:#64748b}
.filters select,.filters input{height:40px;min-width:0;padding:0 10px;border:1px solid #cbd5df;border-radius:5px;background:white;color:#1e2938;font:inherit}
.slot-list,.booking-list-wrap{flex:1;min-height:0;display:flex;flex-direction:column}
.slots,.booking-list{flex:1;min-height:0;border-top:1px solid #e2e8ef;overflow-y:auto;overscroll-behavior:contain;scrollbar-gutter:stable}
.slot-row,.booking-list li{display:flex;align-items:center;justify-content:space-between;gap:16px;min-height:58px;border-bottom:1px solid #e2e8ef}
.slot-row div,.booking-list li>div:first-child{display:grid;gap:5px;min-width:0}
.slot-row strong,.booking-list strong{font-size:14px;font-weight:600}
.slot-row span,.booking-list li span{font-size:12px;color:#64748b}
.slot-row button,.cancel{flex:0 0 auto;border:1px solid #157a67;border-radius:4px;padding:7px 14px;background:#fff;color:#126c5b;font-weight:600;cursor:pointer}
.slot-row button:disabled{border-color:#ccd5dd;color:#8793a1;cursor:not-allowed}
.section-title{flex:0 0 auto;display:flex;align-items:center;justify-content:space-between;margin-bottom:8px}
.clear-bookings{width:32px;height:32px;border:1px solid #cbd5df;background:#fff;border-radius:4px;font-size:16px;cursor:pointer;color:#334155;display:grid;place-items:center}
.clear-bookings:disabled{opacity:.5;cursor:wait}
.booking-actions{display:flex;align-items:center;gap:12px}
.cancel{color:#a13e36;border-color:#d9aaa6;padding:6px 10px}
.cancel:disabled{opacity:.5}
.status{padding:4px 7px;border-radius:3px;background:#e7f3ef;color:#136b58!important}
.status.cancelled{background:#f2f3f4;color:#717c88!important}
.expand-toggle{flex:0 0 auto;align-self:flex-start;margin-top:8px;padding:4px 0;border:0;background:transparent;color:#246b68;font-size:12px;font-weight:600;cursor:pointer}
.state{padding:18px 0;color:#718096;font-size:14px}
.notice{flex:0 0 auto;margin-top:8px;padding:8px 10px;border-radius:4px;font-size:12px}
.error{background:#fff0ee;color:#9b342b}
.success{background:#eaf5f1;color:#126653}
.booking-list{list-style:none;margin:0;padding:0}
@media(max-width:760px){.booking-page{padding:16px 16px 12px}.heading{margin:10px 0 12px;align-items:center;gap:12px}.booking-grid{grid-template-columns:minmax(0,1fr);grid-template-rows:minmax(0,1.05fr) minmax(0,.95fr);gap:12px;padding-top:12px}.availability,.my-bookings{overflow:hidden}h2{font-size:15px;margin-bottom:8px}.filters{grid-template-columns:minmax(0,1fr) minmax(0,1fr);gap:8px;margin-bottom:8px}.filters select,.filters input{height:36px;padding:0 6px;font-size:12px}.slot-row,.booking-list li{min-height:48px;gap:8px}.slot-row strong,.booking-list strong{font-size:12px}.booking-actions{gap:5px}.cancel{padding:5px 7px}.status{padding:3px 5px}.expand-toggle{margin-top:4px}.notice{max-width:100%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}}
@media(max-height:640px){.booking-page{padding-top:10px;padding-bottom:8px}.heading{margin:8px 0}.booking-grid{padding-top:10px}h2{margin-bottom:8px}.slot-row,.booking-list li{min-height:42px}}
</style>
