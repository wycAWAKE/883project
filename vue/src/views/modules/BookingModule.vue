<!-- M3: Seat & room booking workspace, lifecycle check-in/out, credit score, waitlist, M4 fault reporting, and admin console. -->
<template>
  <section class="booking-page">
    <RouterLink to="/home" class="back-link">← Back to home</RouterLink>
    <header class="heading">
      <div>
        <p class="eyebrow">Facilities / M3</p>
        <h1>Room Booking</h1>
      </div>
      <div class="heading-meta">
        <button type="button" class="credit-pill" :class="{ warn: credit.score < 80, banned: credit.isBanned }" @click="showCreditDrawer = !showCreditDrawer">
          Credit: {{ credit.score }} / 100
        </button>
        <span class="timezone">Campus time (UTC+8) · {{ campusClock }}</span>
        <div v-if="isAdmin" class="mode-tabs" role="tablist" aria-label="Booking workspace views">
          <button
            type="button"
            role="tab"
            :aria-selected="activeTab === 'book'"
            :class="['tab-btn', { active: activeTab === 'book' }]"
            @click="switchTab('book')"
          >
            Book a seat
          </button>
          <button
            type="button"
            role="tab"
            :aria-selected="activeTab === 'admin'"
            :class="['tab-btn', { active: activeTab === 'admin' }]"
            @click="switchTab('admin')"
          >
            Admin console
          </button>
        </div>
      </div>
    </header>

    <div v-if="credit.isBanned" class="notice error" role="alert">
      Booking privileges suspended until {{ formatTime(credit.bannedUntil) }} (score {{ credit.score }}/100).
      <RouterLink to="/applications" class="inline-link">Submit appeal in Document Applications</RouterLink>
    </div>

    <div v-if="showCreditDrawer" class="credit-drawer">
      <div class="credit-drawer-head">
        <strong>Credit score history ({{ credit.score }}/100 · {{ credit.violationCount }} violation(s))</strong>
        <RouterLink to="/applications" class="inline-link">Appeal via Document Applications</RouterLink>
      </div>
      <p v-if="!credit.logs?.length" class="muted">No credit deductions or adjustments recorded.</p>
      <ul v-else class="credit-logs">
        <li v-for="log in credit.logs" :key="log.logId">
          <span>{{ log.reason }}</span>
          <strong :class="log.delta < 0 ? 'neg' : 'pos'">{{ log.delta >= 0 ? `+${log.delta}` : log.delta }} → {{ log.scoreAfter }}</strong>
        </li>
      </ul>
    </div>

    <p v-if="error" class="notice error" role="alert">
      {{ error }}
      <RouterLink v-if="authExpired" to="/Login" class="inline-link">Sign in</RouterLink>
    </p>
    <p v-if="feedback" class="notice success" role="status">
      {{ feedback }}
      <RouterLink v-if="lastRepairTicketId" to="/repairs" class="inline-link">Track in Fault Reporting</RouterLink>
    </p>

    <div v-show="activeTab === 'book'" class="booking-grid">
      <section class="availability">
        <div class="section-title">
          <h2>Find a room</h2>
          <div class="title-tools">
            <span class="quota-pill" :class="{ reached: dailyLimit > 0 && dailyUsed >= dailyLimit }">
              Daily quota: {{ dailyUsed }} / {{ dailyLimit }}
            </span>
            <button v-if="seats.length" type="button" class="toggle-map-btn" @click="showSeatMap = !showSeatMap">
              {{ showSeatMap ? 'Hide seat map' : 'Show seat map' }}
            </button>
          </div>
        </div>

        <div class="filters">
          <label>Room
            <select v-model="roomId" :disabled="submitting" @change="loadAvailability()">
              <option v-for="room in rooms" :key="room.roomId" :value="String(room.roomId)">
                {{ room.roomCode }} · {{ room.roomName }} ({{ room.capacity }} seats)
              </option>
            </select>
          </label>
          <label>Date
            <input v-model="date" type="date" :min="today" :max="maxDate" :disabled="submitting" @change="loadAvailability()">
          </label>
        </div>

        <SeatMapGrid
          v-if="showSeatMap && seats.length"
          :seats="seats"
          :active-slot="inspectedSlot"
          :slot-occupancy="slotOccupancy"
          :selected-seat-id="selectedSeatId"
          :slot-blocked="isQuotaReached() || Boolean(busyElsewhere(inspectedSlot)) || isBookedByMe(inspectedSlot) || credit.isBanned"
          :is-slot-past="isPast(inspectedSlot)"
          :is-booked-by-me="isBookedByMe(inspectedSlot)"
          :is-busy-elsewhere="Boolean(busyElsewhere(inspectedSlot))"
          :submitting="submitting"
          :loading="loading"
          @select-seat="seat => selectedSeatId = seat.seatId"
          @book-seat="seat => book(inspectedSlot, seat.seatId)"
          @report-fault="openFaultModal"
          @join-waitlist="joinWaitlistForSlot"
        />

        <div v-if="loading && !slots.length" class="state">Loading availability…</div>
        <div v-else-if="!rooms.length" class="state">No rooms are available.</div>
        <div v-else class="slot-list">
          <div ref="slotList" class="slots" role="region" tabindex="0" aria-label="Fixed time slots" :aria-busy="loading">
            <div
              v-for="slot in slots"
              :key="slot"
              :class="['slot-row', slotClass(slot), { inspecting: inspectedSlot === slot }]"
            >
              <div class="slot-info" @click="inspectSlot(slot)">
                <strong>{{ slot }}</strong>
                <span>{{ slotStatus(slot) }}</span>
              </div>
              <button
                :disabled="isUnavailable(slot) || submitting || loading || credit.isBanned"
                :aria-label="`Book ${slot}`"
                @click="quickBook(slot)"
              >
                {{ slotButtonLabel(slot) }}
              </button>
            </div>
          </div>
        </div>
      </section>

      <section class="my-bookings">
        <div class="section-title">
          <h2>My bookings</h2>
          <button
            class="clear-bookings"
            title="Clear completed, no-show, or cancelled history"
            aria-label="Clear completed, no-show, or cancelled history"
            :disabled="mineLoading || submitting || !hasClearableHistory"
            @click="clearBookingList"
          >
            <Delete />
          </button>
        </div>

        <div class="filter-pills" role="group" aria-label="Filter my bookings by status">
          <button
            v-for="pill in statusPills"
            :key="pill.value"
            type="button"
            :class="['pill-btn', { active: mineFilter === pill.value }]"
            :disabled="mineLoading"
            @click="setMineFilter(pill.value)"
          >
            {{ pill.label }} ({{ mineSummary[pill.summaryKey] ?? 0 }})
          </button>
        </div>

        <div v-if="waitlist.length" class="waitlist-box">
          <strong>My waitlist ({{ waitlist.length }})</strong>
          <ul>
            <li v-for="w in waitlist" :key="w.waitlistId">
              <span>{{ w.roomCode }} · {{ formatDate(w.date) }} · {{ w.timeSlot }} ({{ w.status === 'NOTIFIED' ? 'Seat opened!' : 'Waiting' }})</span>
              <button type="button" class="text-btn" :disabled="submitting" @click="leaveWaitlistEntry(w.waitlistId)">Leave</button>
            </li>
          </ul>
        </div>

        <div v-if="mineLoading && !myBookings.length" class="state">Loading your bookings…</div>
        <div v-else-if="!myBookings.length" class="state">
          {{ mineFilter ? 'No bookings match this filter.' : 'You have no bookings yet.' }}
        </div>
        <div v-else class="booking-list-wrap">
          <ul class="booking-list">
            <li v-for="booking in myBookings" :key="booking.bookingId">
              <div class="booking-meta">
                <strong>
                  {{ booking.roomName }}
                  <span v-if="booking.seatCode" class="seat-badge">Seat {{ booking.seatCode }}</span>
                </strong>
                <span>
                  {{ formatDate(booking.date) }} · {{ booking.timeSlot }}
                  <template v-if="booking.status === 'TEMP_LEAVE' && booking.tempLeaveUntil">
                    · Return by {{ formatTime(booking.tempLeaveUntil).slice(11, 16) }}
                  </template>
                </span>
              </div>
              <div class="booking-actions">
                <span :class="['status', booking.status.toLowerCase()]">{{ statusLabel(booking.status) }}</span>
                <button
                  v-if="booking.status === 'BOOKED' || (booking.status === 'TEMP_LEAVE' && booking.canCheckIn)"
                  type="button"
                  class="action-btn checkin"
                  :disabled="submitting || !booking.canCheckIn"
                  :title="booking.canCheckIn ? 'Check in now' : checkInHint(booking)"
                  @click="runLifecycle(booking.bookingId, 'check-in')"
                >
                  {{ booking.status === 'TEMP_LEAVE' ? 'Return' : 'Check in' }}
                </button>
                <button
                  v-if="booking.canTempLeave"
                  type="button"
                  class="action-btn leave"
                  :disabled="submitting"
                  @click="runLifecycle(booking.bookingId, 'temp-leave')"
                >
                  Temp leave
                </button>
                <button
                  v-if="booking.canCheckOut"
                  type="button"
                  class="action-btn checkout"
                  :disabled="submitting"
                  @click="runLifecycle(booking.bookingId, 'check-out')"
                >
                  Check out
                </button>
                <button
                  v-if="booking.seatId && (booking.status === 'CHECKED_IN' || booking.status === 'BOOKED')"
                  type="button"
                  class="action-btn fault"
                  :disabled="submitting"
                  @click="openFaultModal({ seatId: booking.seatId, seatCode: booking.seatCode, roomName: booking.roomName })"
                >
                  Fault
                </button>
                <button
                  v-if="booking.status === 'BOOKED' && booking.cancellable !== false"
                  class="cancel"
                  :disabled="submitting"
                  @click="requestCancel(booking)"
                >
                  Cancel
                </button>
              </div>
            </li>
          </ul>
          <nav class="pagination" aria-label="My bookings pagination">
            <button type="button" :disabled="minePage <= 1 || mineLoading" @click="changeMinePage(minePage - 1)">Previous</button>
            <span>Page {{ minePage }} of {{ mineTotalPages }} · {{ mineTotal }} total</span>
            <button type="button" :disabled="minePage >= mineTotalPages || mineLoading" @click="changeMinePage(minePage + 1)">Next</button>
          </nav>
        </div>
      </section>
    </div>

    <BookingAdminConsole
      v-if="isAdmin && activeTab === 'admin'"
      ref="adminConsole"
      @feedback="msg => { error = ''; feedback = msg; lastRepairTicketId = null }"
      @error="e => handleError(e, 'Administrator action failed.')"
      @rooms-changed="handleAdminRoomsChanged"
    />

    <!-- Cancel Confirmation Modal -->
    <div v-if="pendingCancelBooking" class="modal-backdrop" @click.self="pendingCancelBooking = null">
      <div class="modal-dialog" role="alertdialog" aria-modal="true" aria-labelledby="cancel-dialog-title">
        <h3 id="cancel-dialog-title">Cancel booking?</h3>
        <p class="modal-text">
          Release <strong>{{ pendingCancelBooking.roomName }}</strong>
          <template v-if="pendingCancelBooking.seatCode"> (Seat {{ pendingCancelBooking.seatCode }})</template>
          on <strong>{{ formatDate(pendingCancelBooking.date) }}</strong>
          ({{ pendingCancelBooking.timeSlot }})?
        </p>
        <div class="modal-actions">
          <button type="button" class="secondary-btn" :disabled="submitting" @click="pendingCancelBooking = null">Keep booking</button>
          <button type="button" class="danger-btn" :disabled="submitting" @click="confirmCancel">Confirm cancellation</button>
        </div>
      </div>
    </div>

    <!-- Seat Fault Modal (M3 Booking Fault Management + Optional M4 Linkage) -->
    <div v-if="faultSeat" class="modal-backdrop" @click.self="faultSeat = null">
      <div class="modal-dialog" role="dialog" aria-modal="true" aria-labelledby="fault-dialog-title">
        <h3 id="fault-dialog-title">Report seat fault · Seat {{ faultSeat.seatCode }}</h3>
        <p class="modal-text">
          Choose whether Seat <strong>{{ faultSeat.seatCode }}</strong> is still usable with a warning
          (<strong>Minor issue</strong>) or must be disabled for repair (<strong>Critical fault</strong>).
        </p>
        <div class="severity-group" role="radiogroup" aria-label="Fault severity">
          <label :class="['severity-option', { active: faultForm.severity === 'CRITICAL' }]">
            <input v-model="faultForm.severity" type="radio" value="CRITICAL">
            <span>
              <strong>Critical · Unusable</strong>
              <small>Disable booking (Maintenance)</small>
            </span>
          </label>
          <label :class="['severity-option', { active: faultForm.severity === 'MINOR' }]">
            <input v-model="faultForm.severity" type="radio" value="MINOR">
            <span>
              <strong>Minor · Still usable</strong>
              <small>Keep bookable &amp; show ! badge</small>
            </span>
          </label>
        </div>
        <label class="modal-field">Issue title
          <input v-model.trim="faultForm.title" type="text" maxlength="100" placeholder="e.g. Power outlet loose or desk lamp broken">
        </label>
        <label class="modal-field">Description
          <textarea v-model.trim="faultForm.description" rows="3" maxlength="2000" placeholder="Describe the issue in detail" />
        </label>
        <div class="modal-actions">
          <button type="button" class="secondary-btn" :disabled="submitting" @click="faultSeat = null">Cancel</button>
          <button type="button" class="primary-btn" :disabled="submitting || !faultForm.title || !faultForm.description" @click="submitFaultReport">
            Submit fault report
          </button>
        </div>
      </div>
    </div>
  </section>
</template>

<script setup>
import { computed, nextTick, onMounted, onUnmounted, ref } from 'vue'
import { RouterLink } from 'vue-router'
import { Delete } from '@element-plus/icons-vue'
import * as bookingApi from '../../api/booking.js'
import SeatMapGrid from '../../components/booking/SeatMapGrid.vue'
import BookingAdminConsole from '../../components/booking/BookingAdminConsole.vue'
import { bookingVisibilityKey, filterVisibleBookings, hideBookingIds, readHiddenBookingIds } from '../../utils/bookingVisibility.js'

defineProps({ module: { type: Object, required: true } })

const minePageSize = 8
const statusPills = [
  { value: '', summaryKey: 'all', label: 'All' },
  { value: 'ACTIVE', summaryKey: 'active', label: 'Active' },
  { value: 'CHECKED_IN', summaryKey: 'checked_in', label: 'Checked in' },
  { value: 'COMPLETED', summaryKey: 'completed', label: 'Completed' },
  { value: 'HISTORY', summaryKey: 'history', label: 'History' },
]

const sessionInfo = ref(null)
const credit = ref({ score: 100, violationCount: 0, bannedUntil: null, isBanned: false, logs: [] })
const showCreditDrawer = ref(false)
const activeTab = ref('book')
const adminConsole = ref(null)

const rooms = ref([])
const roomId = ref('')
const slots = ref([])
const bookedSlots = ref([])
const unavailableSlots = ref([])
const myBookedSlots = ref([])
const mySeatBySlot = ref({})
const userBusySlots = ref([])
const seats = ref([])
const slotOccupancy = ref({})
const seatCounts = ref({ totalSeats: 0, availableSeats: 0, freeBySlot: {} })
const dailyUsed = ref(0)
const dailyLimit = ref(4)
const advanceDays = ref(30)

const showSeatMap = ref(true)
const inspectedSlot = ref('')
const selectedSeatId = ref(null)

const myBookings = ref([])
const waitlist = ref([])
const mineFilter = ref('')
const minePage = ref(1)
const mineTotal = ref(0)
const mineSummary = ref({ all: 0, active: 0, history: 0, booked: 0, checked_in: 0, temp_leave: 0, completed: 0, no_show: 0, cancelled: 0 })

const loading = ref(false)
const mineLoading = ref(false)
const submitting = ref(false)
const error = ref('')
const feedback = ref('')
const lastRepairTicketId = ref(null)
const authExpired = ref(false)
const slotList = ref(null)
const pendingCancelBooking = ref(null)
const faultSeat = ref(null)
const faultForm = ref({ severity: 'CRITICAL', title: '', description: '' })

let clockTimer
let bookingRequestVersion = 0
let availabilityRequestVersion = 0

function readCampusDateParts() {
  const parts = new Intl.DateTimeFormat('en-CA', {
    timeZone: 'Asia/Shanghai',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hour12: false,
  }).formatToParts(new Date())
  const map = Object.fromEntries(parts.map(part => [part.type, part.value]))
  const hour = map.hour === '24' ? '00' : map.hour
  return {
    dateStr: `${map.year}-${map.month}-${map.day}`,
    clockStr: `${map.month}/${map.day}/${map.year} ${hour}:${map.minute}:${map.second}`,
    hour,
    year: Number(map.year),
    month: Number(map.month),
    day: Number(map.day),
  }
}

function addDaysIso(year, month, day, offset) {
  const d = new Date(Date.UTC(year, month - 1, day + offset))
  return d.toISOString().slice(0, 10)
}

const initialCampus = readCampusDateParts()
const campusClock = ref(initialCampus.clockStr)
const today = ref(initialCampus.dateStr)
const maxDate = computed(() => {
  const [y, m, d] = today.value.split('-').map(Number)
  return addDaysIso(y, m, d, advanceDays.value)
})
const date = ref(initialCampus.dateStr)
let lastCampusDate = initialCampus.dateStr
let lastCampusHour = initialCampus.hour

const safeLocalStorage = (() => {
  const fallback = { getItem: () => null, setItem: () => {} }
  if (typeof window === 'undefined') return fallback
  try { return window.localStorage } catch { return fallback }
})()

const bookingAccount = (() => {
  try {
    if (typeof window === 'undefined') return {}
    return {
      identity: JSON.parse(window.sessionStorage.getItem('identity') || 'null'),
      username: JSON.parse(window.sessionStorage.getItem('user') || '{}').username,
    }
  } catch {
    return {}
  }
})()

const hiddenBookingsKey = ref(bookingVisibilityKey(bookingAccount.identity, bookingAccount.username))
const hiddenBookingIds = ref(readHiddenBookingIds(safeLocalStorage, hiddenBookingsKey.value))

const isAdmin = computed(() => sessionInfo.value?.role === 'admin')
const mineTotalPages = computed(() => Math.max(1, Math.ceil(mineTotal.value / minePageSize)))
const hasClearableHistory = computed(() =>
  (mineSummary.value.history ?? 0) > 0 || myBookings.value.some(b => ['CANCELLED', 'COMPLETED', 'NO_SHOW'].includes(b.status)))

const selectedSeat = computed(() =>
  seats.value.find(s => Number(s.seatId) === Number(selectedSeatId.value)) || null)
const slotValue = item => item.time_slot || item.timeSlot
const selectedSeatOcc = slot =>
  selectedSeat.value ? (slotOccupancy.value?.[slot] || []).find(o => Number(o.seatId) === Number(selectedSeat.value.seatId)) : null
const mySeatCode = slot => {
  if (mySeatBySlot.value?.[slot]) return mySeatBySlot.value[slot]
  const mine = (slotOccupancy.value?.[slot] || []).find(o => o.isMine)
  return mine?.seatCode || ''
}
const isBookedByMe = slot => myBookedSlots.value.includes(slot) || bookedSlots.value.some(item => slotValue(item) === slot && item.isMine)
const isBooked = slot => bookedSlots.value.some(item => slotValue(item) === slot)
const isPast = slot => unavailableSlots.value.includes(slot)
const busyElsewhere = slot => userBusySlots.value.find(item => item.timeSlot === slot)
const isQuotaReached = () => dailyLimit.value > 0 && dailyUsed.value >= dailyLimit.value
const isUnavailable = slot => {
  if (isPast(slot) || isBookedByMe(slot) || Boolean(busyElsewhere(slot)) || isQuotaReached()) return true
  if (selectedSeat.value) {
    return selectedSeat.value.status !== 'AVAILABLE' || Boolean(selectedSeatOcc(slot))
  }
  return isBooked(slot)
}

function slotStatus(slot) {
  if (isPast(slot)) return 'Unavailable'
  if (selectedSeat.value) {
    const seat = selectedSeat.value
    if (seat.status === 'MAINTENANCE') {
      return seat.criticalFaultSummary
        ? `Seat ${seat.seatCode} under maintenance (${seat.criticalFaultSummary})`
        : `Seat ${seat.seatCode} under maintenance`
    }
    if (seat.status === 'DISABLED') return `Seat ${seat.seatCode} disabled`
    const occ = selectedSeatOcc(slot)
    if (occ?.isMine) return `Your booking · Seat ${seat.seatCode}`
    if (occ) return `Occupied · Seat ${seat.seatCode}`
    if (isBookedByMe(slot)) {
      const code = mySeatCode(slot)
      return code ? `Seat ${seat.seatCode} free · You already booked ${code}` : `Seat ${seat.seatCode} free · You already have this slot`
    }
    const busy = busyElsewhere(slot)
    if (busy) return busy.roomName ? `Seat ${seat.seatCode} free · Booked in ${busy.roomName}` : `Seat ${seat.seatCode} free · Booked elsewhere`
    if (isQuotaReached()) return 'Daily limit reached'
    const free = seatCounts.value?.freeBySlot?.[slot]
    const totalAvail = seatCounts.value?.availableSeats ?? seats.value.length
    const minorSuffix = Number(seat.minorFaultCount || 0) > 0 && seat.minorFaultSummary
      ? ` · ! ${seat.minorFaultSummary}`
      : ''
    return typeof free === 'number'
      ? `Seat ${seat.seatCode} free (${free}/${totalAvail} room seats free)${minorSuffix}`
      : `Seat ${seat.seatCode} free${minorSuffix}`
  }
  if (isBookedByMe(slot)) return 'Your booking'
  if (isBooked(slot)) return 'Booked'
  const busy = busyElsewhere(slot)
  if (busy) return busy.roomName ? `Booked elsewhere (${busy.roomName})` : 'Booked elsewhere'
  if (isQuotaReached()) return 'Daily limit reached'
  return 'Available'
}

function slotButtonLabel(slot) {
  if (isPast(slot)) return 'Unavailable'
  if (selectedSeat.value) {
    const seat = selectedSeat.value
    if (seat.status === 'MAINTENANCE') return 'Maintenance'
    if (seat.status === 'DISABLED') return 'Disabled'
    const occ = selectedSeatOcc(slot)
    if (occ?.isMine) return 'Booked'
    if (occ) return 'Occupied'
    if (isBookedByMe(slot)) return 'Slot taken'
    if (busyElsewhere(slot)) return 'Conflict'
    if (isQuotaReached()) return 'Limit'
    return 'Book'
  }
  if (isBookedByMe(slot) || isBooked(slot)) return 'Booked'
  if (busyElsewhere(slot)) return 'Conflict'
  if (isQuotaReached()) return 'Limit'
  return 'Book'
}

function slotClass(slot) {
  if (isBookedByMe(slot)) return 'mine'
  if (isUnavailable(slot)) return 'unavailable'
  return 'available'
}

function statusLabel(status) {
  return ({
    BOOKED: 'Booked', CHECKED_IN: 'Checked in', TEMP_LEAVE: 'Temp leave',
    COMPLETED: 'Completed', NO_SHOW: 'No-show', CANCELLED: 'Cancelled',
  })[status] || status
}

const formatDate = value => String(value || '').slice(0, 10)
const formatTime = value => String(value || '').replace('T', ' ').slice(0, 16)
const checkInHint = booking => `Check-in opens 15 min before ${String(booking.timeSlot || '').slice(0, 5)} on ${formatDate(booking.date)}`

function handleError(e, fallback) {
  error.value = e?.message || fallback
  authExpired.value = e?.status === 401
}

function firstFreeSeatId(slot) {
  if (!seats.value.length || !slot) return null
  const occupied = new Set((slotOccupancy.value?.[slot] || []).map(o => Number(o.seatId)))
  const free = seats.value.find(s => s.status === 'AVAILABLE' && !occupied.has(Number(s.seatId)))
  return free ? Number(free.seatId) : null
}

function inspectSlot(slot) {
  inspectedSlot.value = slot
  const currentExists = seats.value.some(s => Number(s.seatId) === Number(selectedSeatId.value))
  if (!currentExists) {
    selectedSeatId.value = firstFreeSeatId(slot) ?? (seats.value[0] ? Number(seats.value[0].seatId) : null)
  }
}

async function initSession() {
  try {
    const info = await bookingApi.loadBookingSession()
    sessionInfo.value = info
    if (info?.dailyLimit) dailyLimit.value = info.dailyLimit
    if (info?.rules?.advanceDays) advanceDays.value = info.rules.advanceDays
    if (info?.credit) credit.value = info.credit
    if (info?.role && info?.username) {
      hiddenBookingsKey.value = bookingVisibilityKey(info.role, info.username)
      hiddenBookingIds.value = readHiddenBookingIds(safeLocalStorage, hiddenBookingsKey.value)
    }
  } catch (e) {
    if (e?.status === 401) handleError(e, 'Please sign in to access room bookings.')
  }
}

async function loadCredit() {
  try {
    const c = await bookingApi.getMyCredit()
    if (c) credit.value = c
  } catch { /* Keep current credit snapshot on transient refresh failure. */ }
}

async function loadWaitlist() {
  try {
    waitlist.value = await bookingApi.listMyWaitlist() || []
  } catch { /* Non-fatal if waitlist endpoint unavailable in legacy mocks. */ }
}

async function loadRooms() {
  try {
    const list = await bookingApi.listRooms()
    rooms.value = list || []
    if (!rooms.value.some(r => String(r.roomId) === roomId.value)) {
      roomId.value = rooms.value[0] ? String(rooms.value[0].roomId) : ''
    }
    if (roomId.value) await loadAvailability()
  } catch (e) {
    handleError(e, 'Could not load rooms. Please retry.')
  }
}

async function loadAvailability({ preservePosition = false, scrollTop: savedScrollTop } = {}) {
  if (!roomId.value || !date.value) return
  const version = ++availabilityRequestVersion
  const scrollTop = savedScrollTop ?? (preservePosition ? slotList.value?.scrollTop || 0 : 0)
  loading.value = true
  error.value = ''
  if (!preservePosition) {
    slots.value = []
    bookedSlots.value = []
    unavailableSlots.value = []
    myBookedSlots.value = []
    mySeatBySlot.value = {}
    userBusySlots.value = []
    seats.value = []
    slotOccupancy.value = {}
  }
  try {
    const data = await bookingApi.getAvailability({ roomId: roomId.value, date: date.value })
    if (version !== availabilityRequestVersion) return
    slots.value = data.timeSlots || []
    bookedSlots.value = data.bookedSlots || []
    unavailableSlots.value = data.unavailableSlots || []
    myBookedSlots.value = data.myBookedSlots || []
    mySeatBySlot.value = data.mySeatBySlot || {}
    userBusySlots.value = data.userBusySlots || []
    seats.value = data.seats || []
    slotOccupancy.value = data.slotOccupancy || {}
    seatCounts.value = data.seatCounts || { totalSeats: seats.value.length, availableSeats: seats.value.length, freeBySlot: {} }
    if (typeof data.dailyUsed === 'number') dailyUsed.value = data.dailyUsed
    if (typeof data.dailyLimit === 'number') dailyLimit.value = data.dailyLimit
    if (typeof data.advanceDays === 'number') advanceDays.value = data.advanceDays

    const defaultSlot = slots.value.find(s => !isPast(s)) || slots.value[0] || ''
    if (!inspectedSlot.value || !slots.value.includes(inspectedSlot.value)) {
      inspectedSlot.value = defaultSlot
    }
    inspectSlot(inspectedSlot.value)
  } catch (e) {
    if (version === availabilityRequestVersion) handleError(e, 'Could not load availability. Please retry.')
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
    const data = await bookingApi.listMyBookings({
      status: mineFilter.value || undefined,
      page: minePage.value,
      pageSize: minePageSize,
    })
    if (version !== bookingRequestVersion) return
    hiddenBookingIds.value = new Set([
      ...hiddenBookingIds.value,
      ...readHiddenBookingIds(safeLocalStorage, hiddenBookingsKey.value),
    ])
    const records = Array.isArray(data) ? data : (data?.records || [])
    myBookings.value = filterVisibleBookings(records, hiddenBookingIds.value).sort((a, b) => {
      const createdDifference = Date.parse(b.createdAt) - Date.parse(a.createdAt)
      return Number.isNaN(createdDifference) || createdDifference === 0
        ? Number(b.bookingId) - Number(a.bookingId)
        : createdDifference
    })
    if (!Array.isArray(data)) {
      mineTotal.value = Number(data?.total ?? records.length)
      const rawSummary = data?.summary || { all: mineTotal.value, booked: 0, checked_in: 0, temp_leave: 0, completed: 0, no_show: 0, cancelled: 0 }
      mineSummary.value = {
        ...rawSummary,
        active: rawSummary.active ?? ((rawSummary.booked || 0) + (rawSummary.checked_in || 0) + (rawSummary.temp_leave || 0)),
        history: rawSummary.history ?? ((rawSummary.completed || 0) + (rawSummary.cancelled || 0) + (rawSummary.no_show || 0)),
      }
      if (!records.length && minePage.value > 1) {
        minePage.value -= 1
        await loadMine()
      }
    }
  } catch (e) {
    if (version === bookingRequestVersion) handleError(e, 'Could not load your bookings.')
  } finally {
    if (version === bookingRequestVersion) mineLoading.value = false
  }
}

function setMineFilter(status) {
  if (mineFilter.value === status) return
  mineFilter.value = status
  minePage.value = 1
  loadMine()
}

function changeMinePage(nextPage) {
  if (nextPage < 1 || nextPage > mineTotalPages.value || mineLoading.value) return
  minePage.value = nextPage
  loadMine()
}

async function clearBookingList() {
  if (mineLoading.value || submitting.value || !hasClearableHistory.value) return
  submitting.value = true
  error.value = ''
  lastRepairTicketId.value = null
  try {
    await bookingApi.clearMyBookingHistory()
    hiddenBookingIds.value = hideBookingIds(safeLocalStorage, hiddenBookingsKey.value, myBookings.value, hiddenBookingIds.value)
    if (mineFilter.value === 'HISTORY' || mineFilter.value === 'COMPLETED') mineFilter.value = ''
    minePage.value = 1
    await loadMine()
    feedback.value = 'Booking history cleared.'
  } catch (e) {
    handleError(e, 'Could not clear booking history.')
  } finally {
    submitting.value = false
  }
}

function quickBook(timeSlot) {
  inspectSlot(timeSlot)
  const freeSeat = seats.value.length
    ? (selectedSeatId.value && !(slotOccupancy.value?.[timeSlot] || []).some(o => Number(o.seatId) === Number(selectedSeatId.value))
      ? selectedSeatId.value
      : firstFreeSeatId(timeSlot))
    : null
  book(timeSlot, freeSeat)
}

async function book(timeSlot, seatIdToBook = null) {
  if (submitting.value || loading.value || credit.value.isBanned) return
  if (seatIdToBook == null && isUnavailable(timeSlot)) return
  if (isPast(timeSlot) || isBookedByMe(timeSlot) || Boolean(busyElsewhere(timeSlot)) || isQuotaReached()) return
  const scrollTop = slotList.value?.scrollTop || 0
  if (seatIdToBook != null) selectedSeatId.value = Number(seatIdToBook)
  submitting.value = true
  error.value = ''
  lastRepairTicketId.value = null
  authExpired.value = false
  try {
    const payload = { roomId: Number(roomId.value), date: date.value, timeSlot }
    if (seatIdToBook != null) payload.seatId = Number(seatIdToBook)
    const created = await bookingApi.createBooking(payload)
    if (!mineFilter.value || mineFilter.value === 'ACTIVE' || mineFilter.value === 'BOOKED') {
      myBookings.value = [created, ...myBookings.value.filter(b => String(b.bookingId) !== String(created.bookingId))]
      mineTotal.value += 1
    }
    mineSummary.value = {
      ...mineSummary.value,
      all: (mineSummary.value.all || 0) + 1,
      active: (mineSummary.value.active || 0) + 1,
      booked: (mineSummary.value.booked || 0) + 1,
    }
    if (!myBookedSlots.value.includes(timeSlot)) myBookedSlots.value = [...myBookedSlots.value, timeSlot]
    if (created?.seatCode) mySeatBySlot.value = { ...mySeatBySlot.value, [timeSlot]: created.seatCode }
    if (!seats.value.length || seatIdToBook == null) {
      bookedSlots.value = [
        ...bookedSlots.value.filter(item => slotValue(item) !== timeSlot),
        { time_slot: timeSlot, timeSlot, isMine: true },
      ]
    }
    dailyUsed.value += 1
    feedback.value = created?.seatCode ? `Booking confirmed for Seat ${created.seatCode}.` : 'Booking confirmed.'
    await Promise.all([loadAvailability({ preservePosition: true, scrollTop }), loadMine(), loadWaitlist()])
  } catch (e) {
    feedback.value = ''
    await Promise.all([loadAvailability({ preservePosition: true, scrollTop }), loadMine()])
    handleError(e, 'Booking failed. Refresh availability and try again.')
  } finally {
    submitting.value = false
  }
}

function requestCancel(booking) {
  if (!submitting.value) pendingCancelBooking.value = booking
}

async function confirmCancel() {
  const booking = pendingCancelBooking.value
  if (!booking || submitting.value) return
  pendingCancelBooking.value = null
  const scrollTop = slotList.value?.scrollTop || 0
  submitting.value = true
  error.value = ''
  lastRepairTicketId.value = null
  authExpired.value = false
  try {
    await bookingApi.cancelBooking(booking.bookingId)
    myBookings.value = filterVisibleBookings(
      myBookings.value.map(item => item.bookingId === booking.bookingId
        ? { ...item, status: 'CANCELLED', cancellable: false }
        : item),
      hiddenBookingIds.value,
    )
    mineSummary.value = {
      ...mineSummary.value,
      active: Math.max(0, (mineSummary.value.active || 0) - 1),
      history: (mineSummary.value.history || 0) + 1,
      booked: Math.max(0, (mineSummary.value.booked || 0) - 1),
      cancelled: (mineSummary.value.cancelled || 0) + 1,
    }
    if (String(booking.roomId) === roomId.value && formatDate(booking.date) === date.value) {
      bookedSlots.value = bookedSlots.value.filter(item => slotValue(item) !== booking.timeSlot)
      myBookedSlots.value = myBookedSlots.value.filter(slot => slot !== booking.timeSlot)
      const nextMap = { ...mySeatBySlot.value }
      delete nextMap[booking.timeSlot]
      mySeatBySlot.value = nextMap
      dailyUsed.value = Math.max(0, dailyUsed.value - 1)
    }
    feedback.value = 'Booking cancelled and the slot released.'
    await Promise.all([loadAvailability({ preservePosition: true, scrollTop }), loadMine()])
  } catch (e) {
    feedback.value = ''
    await Promise.all([loadAvailability({ preservePosition: true, scrollTop }), loadMine()])
    handleError(e, 'Cancellation failed. Please refresh and retry.')
  } finally {
    submitting.value = false
  }
}

async function runLifecycle(bookingId, action) {
  if (submitting.value) return
  submitting.value = true
  error.value = ''
  lastRepairTicketId.value = null
  try {
    if (action === 'check-in') {
      await bookingApi.checkInBooking(bookingId)
      feedback.value = 'Checked in successfully.'
    } else if (action === 'temp-leave') {
      await bookingApi.tempLeaveBooking(bookingId)
      feedback.value = 'Temporary leave started.'
    } else if (action === 'check-out') {
      await bookingApi.checkOutBooking(bookingId)
      feedback.value = 'Checked out and seat released.'
    }
    await Promise.all([loadMine(), loadAvailability({ preservePosition: true }), loadCredit()])
  } catch (e) {
    handleError(e, 'Could not update booking status.')
  } finally {
    submitting.value = false
  }
}

function openFaultModal(seat) {
  faultForm.value = { severity: 'CRITICAL', title: '', description: '' }
  faultSeat.value = seat
}

async function submitFaultReport() {
  if (!faultSeat.value || submitting.value) return
  const targetSeat = faultSeat.value
  const payload = { ...faultForm.value }
  const isMinor = payload.severity === 'MINOR'
  faultSeat.value = null
  submitting.value = true
  error.value = ''
  try {
    const res = await bookingApi.reportSeatFault(targetSeat.seatId, payload)
    lastRepairTicketId.value = res?.repairTicketId || null
    feedback.value = isMinor
      ? `Minor issue reported for Seat ${targetSeat.seatCode}. Seat stays bookable with a warning badge.`
      : `Critical fault reported for Seat ${targetSeat.seatCode}. Seat marked as maintenance until repaired.`
    await loadAvailability({ preservePosition: true })
  } catch (e) {
    handleError(e, 'Could not submit seat fault report.')
  } finally {
    submitting.value = false
  }
}

async function joinWaitlistForSlot(slot) {
  if (!slot || submitting.value) return
  submitting.value = true
  error.value = ''
  lastRepairTicketId.value = null
  try {
    await bookingApi.joinWaitlist({ roomId: Number(roomId.value), date: date.value, timeSlot: slot })
    feedback.value = `Added to waitlist for ${slot}. You will be notified when a seat opens.`
    await loadWaitlist()
  } catch (e) {
    handleError(e, 'Could not join waitlist.')
  } finally {
    submitting.value = false
  }
}

async function leaveWaitlistEntry(waitlistId) {
  if (submitting.value) return
  submitting.value = true
  error.value = ''
  try {
    await bookingApi.leaveWaitlist(waitlistId)
    feedback.value = 'Removed from waitlist.'
    await loadWaitlist()
  } catch (e) {
    handleError(e, 'Could not leave waitlist.')
  } finally {
    submitting.value = false
  }
}

function switchTab(tab) {
  activeTab.value = tab
  error.value = ''
  if (tab === 'admin') {
    adminConsole.value?.reload?.()
  } else {
    loadRooms()
    loadMine()
    loadCredit()
    loadWaitlist()
  }
}

function handleAdminRoomsChanged() {
  loadRooms()
  loadMine()
}

function tickClock() {
  const current = readCampusDateParts()
  campusClock.value = current.clockStr
  if (current.dateStr !== lastCampusDate) {
    lastCampusDate = current.dateStr
    lastCampusHour = current.hour
    today.value = current.dateStr
    if (date.value < current.dateStr) date.value = current.dateStr
    if (!submitting.value && !loading.value) {
      loadAvailability({ preservePosition: true })
      loadMine()
    }
  } else if (current.hour !== lastCampusHour) {
    lastCampusHour = current.hour
    if (date.value === today.value && !submitting.value && !loading.value) {
      loadAvailability({ preservePosition: true })
    }
  }
}

onMounted(async () => {
  clockTimer = window.setInterval(tickClock, 1000)
  await initSession()
  await Promise.all([loadRooms(), loadMine(), loadWaitlist()])
})

onUnmounted(() => {
  if (clockTimer) window.clearInterval(clockTimer)
})
</script>

<style scoped>
.booking-page{height:100%;min-height:0;max-width:1240px;margin:0 auto;padding:22px 28px;color:#1e2938;display:flex;flex-direction:column;overflow:hidden}
.back-link{flex:0 0 auto;color:#526c88;text-decoration:none;font-size:13px}
.heading{flex:0 0 auto;display:flex;align-items:flex-end;justify-content:space-between;gap:14px;margin:12px 0;flex-wrap:wrap}
.heading-meta{display:flex;align-items:center;gap:12px;flex-wrap:wrap}
.eyebrow{font-size:12px;color:#68788c;margin-bottom:4px}
h1{font-size:26px;line-height:1.25}
h2{font-size:17px;line-height:1.3;margin:0}
.timezone{font-size:12px;color:#5f7288}
.credit-pill{border:1px solid #cbd5df;background:#f8fafc;color:#1e2938;border-radius:999px;padding:4px 10px;font-size:12px;font-weight:600;cursor:pointer}
.credit-pill.warn{border-color:#f59e0b;background:#fffbeb;color:#92400e}
.credit-pill.banned{border-color:#dc2626;background:#fef2f2;color:#991b1b}
.credit-drawer{flex:0 0 auto;margin-bottom:10px;padding:10px 12px;border:1px solid #dce4eb;border-radius:6px;background:#fafcfe;font-size:12px;display:grid;gap:6px}
.credit-drawer-head{display:flex;justify-content:space-between;gap:10px;flex-wrap:wrap}
.credit-logs{list-style:none;margin:0;padding:0;display:grid;gap:4px;max-height:110px;overflow-y:auto}
.credit-logs li{display:flex;justify-content:space-between;gap:10px}
.credit-logs .neg{color:#991b1b}
.credit-logs .pos{color:#126653}
.mode-tabs,.filter-pills{display:flex;gap:6px;flex-wrap:wrap}
.tab-btn,.pill-btn{border:1px solid #cbd5df;border-radius:5px;padding:5px 9px;background:#fff;color:#334155;font-size:11.5px;font-weight:600;cursor:pointer}
.tab-btn.active,.pill-btn.active{border-color:#157a67;background:#eaf5f1;color:#126653}
.booking-grid{flex:1;min-height:0;display:grid;grid-template-columns:minmax(0,1.15fr) minmax(320px,.9fr);gap:28px;border-top:1px solid #dce4eb;padding-top:14px}
.availability,.my-bookings{display:flex;flex-direction:column;min-width:0;min-height:0}
.section-title{flex:0 0 auto;display:flex;align-items:center;justify-content:space-between;gap:8px;margin-bottom:10px;flex-wrap:wrap}
.title-tools{display:flex;align-items:center;gap:8px}
.quota-pill{font-size:12px;font-weight:600;padding:3px 8px;border-radius:4px;background:#eef4f8;color:#35506b}
.quota-pill.reached{background:#fff0ee;color:#9b342b}
.toggle-map-btn{border:1px solid #cbd5df;background:#fff;color:#334155;border-radius:4px;padding:3px 8px;font-size:11px;font-weight:600;cursor:pointer}
.filters{flex:0 0 auto;display:grid;grid-template-columns:1fr 1fr;gap:12px;margin-bottom:10px}
.filters label,.modal-field{display:grid;gap:5px;font-size:12px;color:#64748b}
.filters select,.filters input,.modal-field input,.modal-field textarea{height:36px;min-width:0;padding:0 10px;border:1px solid #cbd5df;border-radius:5px;background:white;color:#1e2938;font:inherit}
.modal-field textarea{height:auto;padding:8px 10px;resize:vertical}
.slot-list,.booking-list-wrap{flex:1;min-height:0;display:flex;flex-direction:column}
.slots,.booking-list{flex:1;min-height:140px;border-top:1px solid #e2e8ef;overflow-y:auto;overscroll-behavior:contain;scrollbar-gutter:stable;list-style:none;margin:0;padding:0}
.slot-row,.booking-list li{display:flex;align-items:center;justify-content:space-between;gap:12px;min-height:52px;padding:6px 4px;border-bottom:1px solid #e2e8ef}
.slot-row.mine{background:#f5fbf8}
.slot-row.inspecting{box-shadow:inset 3px 0 0 #157a67}
.slot-info{cursor:pointer}
.slot-row div,.booking-meta{display:grid;gap:3px;min-width:0}
.slot-row strong,.booking-list strong{font-size:14px;font-weight:600;word-break:break-word}
.slot-row span,.booking-list li span{font-size:12px;color:#64748b;word-break:break-word}
.seat-badge{display:inline-block;margin-left:6px;padding:1px 6px;border-radius:3px;background:#eef4f8;color:#35506b;font-size:11px}
.slot-row button,.cancel,.primary-btn,.secondary-btn,.danger-btn{flex:0 0 auto;border:1px solid #157a67;border-radius:4px;padding:6px 12px;background:#fff;color:#126c5b;font-weight:600;font-size:12px;cursor:pointer}
.primary-btn{background:#157a67;color:#fff}
.secondary-btn{border-color:#cbd5df;color:#334155}
.danger-btn{border-color:#a13e36;background:#a13e36;color:#fff}
.slot-row button:disabled,.primary-btn:disabled,.secondary-btn:disabled,.danger-btn:disabled{opacity:.65;cursor:not-allowed;border-color:#cbd5df}
.slot-row button:disabled{background:#f1f5f9;border-color:#cbd5df;color:#94a3b8}
.filter-pills{flex:0 0 auto;margin-bottom:8px}
.waitlist-box{flex:0 0 auto;margin-bottom:8px;padding:8px 10px;border:1px solid #d5e3f0;background:#f4f8fc;border-radius:5px;font-size:12px;display:grid;gap:4px}
.waitlist-box ul{list-style:none;margin:0;padding:0;display:grid;gap:4px}
.waitlist-box li{display:flex;align-items:center;justify-content:space-between;gap:8px}
.text-btn{border:0;background:transparent;color:#9b342b;font-size:11px;font-weight:600;cursor:pointer}
.clear-bookings{width:32px;height:32px;border:1px solid #cbd5df;background:#fff;border-radius:4px;font-size:16px;cursor:pointer;color:#334155;display:grid;place-items:center}
.clear-bookings:disabled{opacity:.45;cursor:not-allowed}
.booking-actions{display:flex;align-items:center;gap:6px;flex-wrap:wrap;justify-content:flex-end}
.action-btn{border:1px solid #cbd5df;border-radius:4px;padding:4px 8px;background:#fff;font-size:11px;font-weight:600;cursor:pointer}
.action-btn.checkin{border-color:#157a67;color:#126c5b}
.action-btn.leave{border-color:#d97706;color:#92400e}
.action-btn.checkout{border-color:#2563eb;color:#1d4ed8}
.action-btn.fault{border-color:#d97706;background:#fffbeb;color:#92400e}
.cancel{color:#a13e36;border-color:#d9aaa6;padding:4px 8px;font-size:11px}
.cancel:disabled,.action-btn:disabled{opacity:.5;cursor:not-allowed}
.status{padding:3px 7px;border-radius:3px;font-size:11px;font-weight:600;background:#e7f3ef;color:#136b58!important}
.status.checked_in{background:#dbeafe;color:#1d4ed8!important}
.status.temp_leave{background:#fef3c7;color:#92400e!important}
.status.completed{background:#e8eef6;color:#335075!important}
.status.no_show{background:#fee2e2;color:#991b1b!important}
.status.cancelled{background:#f2f3f4;color:#717c88!important}
.pagination{flex:0 0 auto;display:flex;align-items:center;justify-content:space-between;gap:12px;padding-top:8px;font-size:12px;color:#5f7288}
.pagination button{border:1px solid #cbd5df;border-radius:4px;padding:4px 10px;background:#fff;color:#334155;font-size:12px;cursor:pointer}
.pagination button:disabled{opacity:.45;cursor:not-allowed}
.state,.muted{padding:14px 0;color:#718096;font-size:13px}
.notice{flex:0 0 auto;margin:0 0 8px;padding:8px 10px;border-radius:4px;font-size:12px}
.error{background:#fff0ee;color:#9b342b}
.success{background:#eaf5f1;color:#126653}
.inline-link{margin-left:8px;color:inherit;font-weight:700}
.modal-backdrop{position:fixed;inset:0;background:rgba(15,23,42,.45);display:grid;place-items:center;padding:16px;z-index:1000}
.modal-dialog{width:min(440px,100%);background:#fff;border-radius:8px;padding:20px;box-shadow:0 20px 45px rgba(15,23,42,.22);display:grid;gap:12px}
.modal-dialog h3{margin:0;font-size:18px;color:#1e2938}
.modal-text{margin:0;font-size:13px;line-height:1.5;color:#475569}
.severity-group{display:grid;grid-template-columns:1fr 1fr;gap:8px}
.severity-option{display:flex;align-items:flex-start;gap:8px;border:1px solid #cbd5df;border-radius:6px;padding:8px 10px;cursor:pointer;background:#f8fafc}
.severity-option.active{border-color:#157a67;background:#eaf5f1}
.severity-option input{margin-top:3px;accent-color:#157a67}
.severity-option span{display:grid;gap:2px}
.severity-option strong{font-size:12px;color:#1e2938}
.severity-option small{font-size:11px;color:#64748b}
.modal-actions{display:flex;justify-content:flex-end;gap:10px}
@media(max-width:760px){
  .booking-page{padding:14px 14px 10px}
  .heading{margin:8px 0 10px;align-items:flex-start;gap:8px}
  .booking-grid{grid-template-columns:minmax(0,1fr);grid-template-rows:minmax(0,1.05fr) minmax(0,.95fr);gap:10px;padding-top:10px}
  .availability,.my-bookings{overflow:hidden}
  h2{font-size:15px}
  .filters{grid-template-columns:minmax(0,1fr) minmax(0,1fr);gap:8px;margin-bottom:8px}
  .filters select,.filters input{height:34px;padding:0 6px;font-size:12px}
  .slot-row,.booking-list li{min-height:46px;gap:8px}
  .slot-row strong,.booking-list strong{font-size:12px}
  .notice{max-width:100%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
}
@media(max-height:640px){
  .booking-page{padding-top:10px;padding-bottom:8px}
  .heading{margin:6px 0}
  .booking-grid{padding-top:8px}
  .slot-row,.booking-list li{min-height:42px}
}
</style>
