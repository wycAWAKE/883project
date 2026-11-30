<template>
  <div class="admin-panel">
    <div class="admin-subtabs" role="tablist" aria-label="Administrator sections">
      <button
        v-for="tab in subTabs"
        :key="tab.id"
        type="button"
        role="tab"
        :aria-selected="subTab === tab.id"
        :class="['pill-btn', { active: subTab === tab.id }]"
        @click="switchSubTab(tab.id)"
      >
        {{ tab.label }}<template v-if="tab.id === 'faults' && analytics?.kpis?.openFaults"> ({{ analytics.kpis.openFaults }})</template>
      </button>
    </div>

    <!-- 1. Analytics & Audit -->
    <section v-show="subTab === 'analytics'" class="admin-section scroll-section">
      <div v-if="analyticsLoading && !analytics" class="state">Loading analytics…</div>
      <template v-else-if="analytics">
        <div class="kpi-grid">
          <div class="kpi-card"><span>Rooms (Active/Total)</span><strong>{{ analytics.kpis.activeRooms }} / {{ analytics.kpis.totalRooms }}</strong></div>
          <div class="kpi-card"><span>Seats (Avail/Total)</span><strong>{{ analytics.kpis.availableSeats }} / {{ analytics.kpis.totalSeats }}</strong></div>
          <div class="kpi-card"><span>Today Bookings</span><strong>{{ analytics.kpis.todayBookings }}</strong></div>
          <div class="kpi-card"><span>Checked-in Now</span><strong>{{ analytics.kpis.activeCheckedIn }}</strong></div>
          <div class="kpi-card"><span>30d No-show Rate</span><strong>{{ analytics.kpis.noShowRate }}%</strong></div>
          <div class="kpi-card"><span>Suspended Accounts</span><strong>{{ analytics.kpis.suspendedAccounts }}</strong></div>
          <div class="kpi-card"><span>Open Faults</span><strong>{{ analytics.kpis.openFaults ?? 0 }}</strong></div>
        </div>

        <div class="analytics-grid">
          <div class="panel-box">
            <h3>Room occupancy today</h3>
            <table class="data-table">
              <thead>
                <tr><th>Room</th><th>Seats (Avail)</th><th>Maint.</th><th>Today</th><th>Occupancy</th><th>7d</th></tr>
              </thead>
              <tbody>
                <tr v-for="row in analytics.roomStats" :key="row.roomId">
                  <td><strong>{{ row.roomCode }}</strong> · {{ row.roomName }}</td>
                  <td>{{ row.availableSeats }} / {{ row.totalSeats }}</td>
                  <td>{{ row.maintenanceSeats }}</td>
                  <td>{{ row.todayBookings }}</td>
                  <td>{{ row.occupancyRate }}%</td>
                  <td>{{ row.bookings7d }}</td>
                </tr>
              </tbody>
            </table>
          </div>

          <div class="panel-box">
            <h3>Peak hours (30 days)</h3>
            <div class="bar-list">
              <div v-for="slot in analytics.peakSlots" :key="slot.timeSlot" class="bar-row">
                <span class="bar-label">{{ slot.timeSlot.slice(0, 5) }}</span>
                <div class="bar-track"><div class="bar-fill" :style="{ width: barWidth(slot.count) }" /></div>
                <span class="bar-val">{{ slot.count }}</span>
              </div>
            </div>
          </div>
        </div>

        <div class="panel-box">
          <h3>Recent audit log</h3>
          <p v-if="!analytics.recentAudits.length" class="muted">No audit events recorded yet.</p>
          <ul v-else class="audit-list">
            <li v-for="log in analytics.recentAudits" :key="log.auditId">
              <strong>{{ log.action }}</strong>
              <span>{{ log.targetType }} #{{ log.targetId }} · {{ log.detail }}</span>
              <time>{{ log.actorId }} · {{ formatTime(log.createdAt) }}</time>
            </li>
          </ul>
        </div>
      </template>
    </section>

    <!-- 2. All Bookings -->
    <section v-show="subTab === 'bookings'" class="admin-section">
      <form class="admin-filters" @submit.prevent="applyBookingFilters">
        <label>Status
          <select v-model="filters.status" @change="applyBookingFilters">
            <option value="">All statuses ({{ bookingSummary.all ?? 0 }})</option>
            <option value="BOOKED">Booked ({{ bookingSummary.booked ?? 0 }})</option>
            <option value="CHECKED_IN">Checked in ({{ bookingSummary.checked_in ?? 0 }})</option>
            <option value="TEMP_LEAVE">Temp leave ({{ bookingSummary.temp_leave ?? 0 }})</option>
            <option value="COMPLETED">Completed ({{ bookingSummary.completed ?? 0 }})</option>
            <option value="NO_SHOW">No-show ({{ bookingSummary.no_show ?? 0 }})</option>
            <option value="CANCELLED">Cancelled ({{ bookingSummary.cancelled ?? 0 }})</option>
          </select>
        </label>
        <label>Room
          <select v-model="filters.roomId" @change="applyBookingFilters">
            <option value="">All rooms</option>
            <option v-for="room in rooms" :key="room.roomId" :value="String(room.roomId)">
              {{ room.roomCode }} · {{ room.roomName }}
            </option>
          </select>
        </label>
        <label>Date
          <input v-model="filters.date" type="date" @change="applyBookingFilters">
        </label>
        <label>Search
          <input v-model.trim="filters.search" type="text" maxlength="100" placeholder="Account, seat, or room">
        </label>
        <div class="admin-filter-actions">
          <button type="submit" class="primary-btn" :disabled="bookingsLoading">Filter</button>
          <button type="button" class="secondary-btn" :disabled="bookingsLoading" @click="resetBookingFilters">Reset</button>
        </div>
      </form>

      <div v-if="bookingsLoading && !bookings.length" class="state">Loading campus bookings…</div>
      <div v-else-if="!bookings.length" class="state">No matching bookings found.</div>
      <div v-else class="admin-table-wrap">
        <ul class="admin-list">
          <li v-for="b in bookings" :key="b.bookingId">
            <div class="admin-row-main">
              <strong>
                {{ b.roomCode }} · {{ b.roomName }}
                <span v-if="b.seatCode" class="seat-badge">Seat {{ b.seatCode }}</span>
              </strong>
              <span>
                {{ formatDate(b.date) }} · {{ b.timeSlot }} · Owner: {{ b.accountId || b.username }}
                <template v-if="b.violationReason"> · {{ b.violationReason }}</template>
              </span>
            </div>
            <div class="booking-actions">
              <span :class="['status', b.status.toLowerCase()]">{{ statusLabel(b.status) }}</span>
              <button
                v-if="b.adminCancellable"
                type="button"
                class="secondary-btn"
                :disabled="submitting"
                @click="openBookingModal('cancel', b)"
              >
                Force cancel
              </button>
              <button
                v-if="b.adminCancellable"
                type="button"
                class="cancel"
                :disabled="submitting"
                @click="openBookingModal('violation', b)"
              >
                Mark no-show
              </button>
            </div>
          </li>
        </ul>
        <nav class="pagination" aria-label="Admin bookings pagination">
          <button type="button" :disabled="bookingPage <= 1 || bookingsLoading" @click="changeBookingPage(bookingPage - 1)">Previous</button>
          <span>Page {{ bookingPage }} of {{ bookingTotalPages }} · {{ bookingTotal }} total</span>
          <button type="button" :disabled="bookingPage >= bookingTotalPages || bookingsLoading" @click="changeBookingPage(bookingPage + 1)">Next</button>
        </nav>
      </div>
    </section>

    <!-- 3. Rooms & Seats -->
    <section v-show="subTab === 'rooms'" class="admin-section scroll-section">
      <form class="add-room-form" @submit.prevent="createRoom">
        <label>Room code
          <input v-model.trim="newRoom.roomCode" type="text" maxlength="30" placeholder="e.g. LIB-205" required>
        </label>
        <label>Room name
          <input v-model.trim="newRoom.roomName" type="text" maxlength="100" placeholder="e.g. Library Study Room 205" required>
        </label>
        <label>Seats (Capacity)
          <input v-model.number="newRoom.capacity" type="number" min="1" max="500" required>
        </label>
        <button type="submit" class="primary-btn" :disabled="submitting">Add room</button>
      </form>

      <div v-if="roomsLoading && !rooms.length" class="state">Loading rooms…</div>
      <div v-else class="room-cards">
        <article v-for="room in rooms" :key="room.roomId" class="room-card">
          <div class="room-card-head">
            <div v-if="editingRoomId === room.roomId" class="room-edit-row">
              <span class="room-code-tag">{{ room.roomCode }}</span>
              <input v-model.trim="editRoomForm.roomName" type="text" maxlength="100" aria-label="Room name">
              <input v-model.number="editRoomForm.capacity" type="number" min="1" max="500" aria-label="Capacity" class="cap-input">
              <button type="button" class="primary-btn" :disabled="submitting" @click="saveRoomEdit(room.roomId)">Save</button>
              <button type="button" class="secondary-btn" :disabled="submitting" @click="editingRoomId = null">Cancel</button>
            </div>
            <template v-else>
              <div class="admin-row-main">
                <strong>{{ room.roomCode }} · {{ room.roomName }}</strong>
                <span>Capacity / Seats: {{ room.capacity }} · Upcoming active bookings: {{ room.activeBookingCount || 0 }}</span>
              </div>
              <div class="booking-actions">
                <span :class="['status', room.active ? 'booked' : 'cancelled']">{{ room.active ? 'Active' : 'Disabled' }}</span>
                <button type="button" class="secondary-btn" :disabled="submitting" @click="toggleSeatManager(room.roomId)">
                  {{ expandedRoomId === room.roomId ? 'Hide seats' : `Manage seats (${(room.seats || []).length})` }}
                </button>
                <button type="button" class="secondary-btn" :disabled="submitting" @click="startRoomEdit(room)">Edit</button>
                <button
                  type="button"
                  :class="room.active ? 'cancel' : 'primary-btn'"
                  :disabled="submitting"
                  @click="toggleRoomActive(room)"
                >
                  {{ room.active ? 'Disable' : 'Enable' }}
                </button>
              </div>
            </template>
          </div>

          <div v-if="expandedRoomId === room.roomId" class="seat-manager">
            <div class="seat-manager-bar">
              <span>Seats in {{ room.roomCode }}</span>
              <div class="add-seat-controls">
                <label class="inline-check"><input v-model="newSeatFlags.hasPower" type="checkbox"> Power</label>
                <label class="inline-check"><input v-model="newSeatFlags.nearWindow" type="checkbox"> Window</label>
                <button type="button" class="primary-btn" :disabled="submitting" @click="addSeat(room.roomId)">+ Add seat</button>
              </div>
            </div>
            <div class="admin-seat-grid">
              <div v-for="seat in (room.seats || [])" :key="seat.seatId" class="admin-seat-item">
                <div class="admin-seat-top">
                  <strong>{{ seat.seatCode }}</strong>
                  <span v-if="seat.repairTicketId" class="ticket-tag">M4 #{{ seat.repairTicketId }}</span>
                  <button
                    type="button"
                    class="remove-seat-btn"
                    title="Remove seat"
                    :disabled="submitting || (room.seats || []).length <= 1"
                    @click="removeSeat(seat.seatId)"
                  >
                    ×
                  </button>
                </div>
                <select :value="seat.status" :disabled="submitting" @change="updateSeat(seat.seatId, { status: $event.target.value })">
                  <option value="AVAILABLE">Available</option>
                  <option value="MAINTENANCE">Maintenance</option>
                  <option value="DISABLED">Disabled</option>
                </select>
                <div class="seat-flag-toggles">
                  <label class="inline-check">
                    <input type="checkbox" :checked="Boolean(seat.hasPower)" :disabled="submitting" @change="updateSeat(seat.seatId, { hasPower: $event.target.checked })">
                    ⚡ Power
                  </label>
                  <label class="inline-check">
                    <input type="checkbox" :checked="Boolean(seat.nearWindow)" :disabled="submitting" @change="updateSeat(seat.seatId, { nearWindow: $event.target.checked })">
                    🪟 Window
                  </label>
                </div>
              </div>
            </div>
          </div>
        </article>
      </div>
    </section>

    <!-- 4. Rules & Credit -->
    <section v-show="subTab === 'rules'" class="admin-section scroll-section">
      <form class="panel-box rules-form" @submit.prevent="saveRules">
        <h3>Fairness & lifecycle rules</h3>
        <div class="rules-grid">
          <label>Daily slot limit<input v-model.number="ruleForm.dailyLimit" type="number" min="1" max="14" required></label>
          <label>Max active bookings<input v-model.number="ruleForm.maxActiveBookings" type="number" min="1" max="50" required></label>
          <label>Advance days<input v-model.number="ruleForm.advanceDays" type="number" min="1" max="60" required></label>
          <label>Check-in grace (min)<input v-model.number="ruleForm.checkinGraceMinutes" type="number" min="5" max="60" required></label>
          <label>Temp-leave limit (min)<input v-model.number="ruleForm.tempLeaveMinutes" type="number" min="10" max="120" required></label>
          <label>No-show penalty<input v-model.number="ruleForm.noShowPenalty" type="number" min="0" max="100" required></label>
          <label>Min credit threshold<input v-model.number="ruleForm.minCreditScore" type="number" min="0" max="100" required></label>
          <label>Suspension days<input v-model.number="ruleForm.banDays" type="number" min="1" max="30" required></label>
        </div>
        <div class="rules-actions">
          <button type="submit" class="primary-btn" :disabled="submitting">Save rules</button>
        </div>
      </form>

      <div class="panel-box">
        <h3>Account credit scores & suspensions</h3>
        <p v-if="!credits.length" class="muted">All accounts currently hold the default 100/100 credit score.</p>
        <table v-else class="data-table">
          <thead>
            <tr><th>Account</th><th>Score</th><th>Violations</th><th>Status</th><th>Action</th></tr>
          </thead>
          <tbody>
            <tr v-for="c in credits" :key="c.accountId">
              <td><strong>{{ c.accountId }}</strong></td>
              <td>{{ c.score }} / 100</td>
              <td>{{ c.violationCount }}</td>
              <td>
                <span :class="['status', c.isBanned ? 'no_show' : 'booked']">
                  {{ c.isBanned ? `Suspended until ${formatTime(c.bannedUntil)}` : 'Good standing' }}
                </span>
              </td>
              <td>
                <button type="button" class="secondary-btn" :disabled="submitting" @click="openCreditModal(c)">
                  Adjust
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <!-- 5. Fault Reports -->
    <section v-show="subTab === 'faults'" class="admin-section scroll-section">
      <div class="fault-filters">
        <label>Status
          <select v-model="faultFilters.status" @change="loadFaults">
            <option value="">All statuses</option>
            <option value="OPEN">Open</option>
            <option value="IN_PROGRESS">In progress</option>
            <option value="RESOLVED">Resolved</option>
          </select>
        </label>
        <label>Severity
          <select v-model="faultFilters.severity" @change="loadFaults">
            <option value="">All severities</option>
            <option value="CRITICAL">Critical (Maintenance)</option>
            <option value="MINOR">Minor (Usable !)</option>
          </select>
        </label>
        <div class="admin-filter-actions">
          <button type="button" class="secondary-btn" :disabled="faultsLoading" @click="loadFaults">Refresh</button>
        </div>
      </div>

      <div v-if="faultsLoading && !faults.length" class="state">Loading seat fault reports…</div>
      <div v-else-if="!faults.length" class="state">No seat fault reports match the selected filters.</div>
      <ul v-else class="fault-list">
        <li v-for="fault in faults" :key="fault.faultId" class="fault-card">
          <div class="fault-card-main">
            <div class="fault-card-head">
              <strong>{{ fault.roomCode }} · {{ fault.roomName }}</strong>
              <span class="seat-badge">Seat {{ fault.seatCode }}</span>
              <span :class="['sev-badge', String(fault.severity || '').toLowerCase()]">
                {{ fault.severity === 'MINOR' ? '! Minor (Usable)' : 'Critical (Maintenance)' }}
              </span>
              <span :class="['status', faultStatusClass(fault.status)]">{{ faultStatusLabel(fault.status) }}</span>
              <span v-if="fault.seatStatus === 'MAINTENANCE'" class="maint-tag">Seat locked</span>
            </div>
            <p class="fault-title">{{ fault.title }}</p>
            <p class="fault-desc">{{ fault.description }}</p>
            <span class="fault-meta">
              Reported by {{ fault.reporterUsername || fault.reporterAccountId }} · {{ formatTime(fault.createdAt) }}
              <template v-if="fault.m4TicketId"> · M4 Ticket #{{ fault.m4TicketId }}</template>
            </span>
            <span v-if="fault.status === 'RESOLVED'" class="fault-resolution">
              Resolved by {{ fault.resolvedBy || 'Admin' }} · {{ formatTime(fault.resolvedAt) }}
              <template v-if="fault.resolutionNote"> · {{ fault.resolutionNote }}</template>
            </span>
          </div>
          <div class="booking-actions">
            <button
              v-if="fault.status === 'OPEN'"
              type="button"
              class="secondary-btn"
              :disabled="submitting"
              @click="startFaultRepair(fault, false)"
            >
              Start repair
            </button>
            <button
              v-if="fault.status !== 'RESOLVED' && fault.severity === 'MINOR' && fault.seatStatus !== 'MAINTENANCE'"
              type="button"
              class="cancel"
              :disabled="submitting"
              @click="startFaultRepair(fault, true)"
            >
              Lock for maintenance
            </button>
            <button
              v-if="fault.status !== 'RESOLVED'"
              type="button"
              class="primary-btn"
              :disabled="submitting"
              @click="openResolveFaultModal(fault)"
            >
              {{ fault.seatStatus === 'MAINTENANCE' ? 'Mark fixed & reopen' : 'Mark resolved' }}
            </button>
          </div>
        </li>
      </ul>
    </section>

    <!-- Booking Force Cancel / Violation Modal -->
    <div v-if="bookingModal" class="modal-backdrop" @click.self="bookingModal = null">
      <div class="modal-dialog" role="alertdialog" aria-modal="true">
        <h3>{{ bookingModal.mode === 'violation' ? 'Mark no-show violation?' : 'Force cancel booking?' }}</h3>
        <p class="modal-text">
          Target: <strong>{{ bookingModal.booking.roomCode }}</strong>
          <template v-if="bookingModal.booking.seatCode"> · Seat {{ bookingModal.booking.seatCode }}</template>
          ({{ formatDate(bookingModal.booking.date) }} · {{ bookingModal.booking.timeSlot }}) for
          <strong>{{ bookingModal.booking.accountId || bookingModal.booking.username }}</strong>.
          <template v-if="bookingModal.mode === 'violation'">
            This releases the seat, deducts credit points, and notifies the user and waitlist.
          </template>
        </p>
        <label class="modal-field">
          Reason
          <textarea v-model.trim="bookingModalReason" rows="3" maxlength="200" placeholder="Enter reason for audit and notification" />
        </label>
        <div class="modal-actions">
          <button type="button" class="secondary-btn" :disabled="submitting" @click="bookingModal = null">Keep</button>
          <button type="button" class="danger-btn" :disabled="submitting" @click="confirmBookingModal">
            {{ bookingModal.mode === 'violation' ? 'Confirm violation' : 'Confirm force cancel' }}
          </button>
        </div>
      </div>
    </div>

    <!-- Credit Adjust Modal -->
    <div v-if="creditModal" class="modal-backdrop" @click.self="creditModal = null">
      <div class="modal-dialog" role="dialog" aria-modal="true">
        <h3>Adjust credit · {{ creditModal.accountId }}</h3>
        <label class="modal-field">Target score (0–100)
          <input v-model.number="creditForm.targetScore" type="number" min="0" max="100">
        </label>
        <label class="inline-check">
          <input v-model="creditForm.liftBan" type="checkbox"> Lift active suspension
        </label>
        <label class="modal-field">Reason
          <textarea v-model.trim="creditForm.reason" rows="2" maxlength="200" placeholder="e.g. Appeal approved" />
        </label>
        <div class="modal-actions">
          <button type="button" class="secondary-btn" :disabled="submitting" @click="creditModal = null">Cancel</button>
          <button type="button" class="primary-btn" :disabled="submitting" @click="confirmCreditAdjust">Save credit</button>
        </div>
      </div>
    </div>

    <!-- Resolve Fault Modal -->
    <div v-if="faultResolveModal" class="modal-backdrop" @click.self="faultResolveModal = null">
      <div class="modal-dialog" role="dialog" aria-modal="true" aria-labelledby="resolve-fault-title">
        <h3 id="resolve-fault-title">
          {{ faultResolveModal.seatStatus === 'MAINTENANCE' ? 'Mark fixed & reopen seat' : 'Mark fault resolved' }}
        </h3>
        <p class="modal-text">
          Target: <strong>{{ faultResolveModal.roomCode }} · Seat {{ faultResolveModal.seatCode }}</strong>
          — {{ faultResolveModal.title }}
        </p>
        <label class="modal-field">Resolution note (optional)
          <textarea
            v-model.trim="faultResolveForm.resolutionNote"
            rows="3"
            maxlength="500"
            placeholder="e.g. Replaced power strip and verified socket output"
          />
        </label>
        <label class="inline-check">
          <input v-model="faultResolveForm.reopenSeat" type="checkbox">
          Reopen seat as Available for student bookings (when no other critical faults remain)
        </label>
        <div class="modal-actions">
          <button type="button" class="secondary-btn" :disabled="submitting" @click="faultResolveModal = null">Cancel</button>
          <button type="button" class="primary-btn" :disabled="submitting" @click="confirmResolveFault">Confirm resolution</button>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import * as bookingApi from '../../api/booking.js'

const emit = defineEmits(['feedback', 'error', 'rooms-changed'])

const subTabs = [
  { id: 'analytics', label: 'Analytics & audit' },
  { id: 'bookings', label: 'All bookings' },
  { id: 'rooms', label: 'Rooms & seats' },
  { id: 'faults', label: 'Fault reports' },
  { id: 'rules', label: 'Rules & credit' },
]

const subTab = ref('analytics')
const submitting = ref(false)

const analytics = ref(null)
const analyticsLoading = ref(false)

const rooms = ref([])
const roomsLoading = ref(false)
const expandedRoomId = ref(null)
const editingRoomId = ref(null)
const editRoomForm = ref({ roomName: '', capacity: 6 })
const newRoom = ref({ roomCode: '', roomName: '', capacity: 6 })
const newSeatFlags = ref({ hasPower: true, nearWindow: false })

const bookings = ref([])
const bookingsLoading = ref(false)
const bookingPage = ref(1)
const bookingPageSize = 10
const bookingTotal = ref(0)
const bookingSummary = ref({})
const filters = ref({ status: '', roomId: '', date: '', search: '' })
const bookingModal = ref(null)
const bookingModalReason = ref('')

const ruleForm = ref({
  dailyLimit: 4, maxActiveBookings: 10, advanceDays: 30, checkinGraceMinutes: 15,
  tempLeaveMinutes: 30, noShowPenalty: 20, minCreditScore: 60, banDays: 3,
})
const credits = ref([])
const creditModal = ref(null)
const creditForm = ref({ targetScore: 100, liftBan: true, reason: '' })

const faults = ref([])
const faultsLoading = ref(false)
const faultFilters = ref({ status: '', severity: '' })
const faultResolveModal = ref(null)
const faultResolveForm = ref({ resolutionNote: '', reopenSeat: true })

const bookingTotalPages = computed(() => Math.max(1, Math.ceil(bookingTotal.value / bookingPageSize)))
const maxPeakCount = computed(() => {
  const counts = (analytics.value?.peakSlots || []).map(s => Number(s.count) || 0)
  return Math.max(1, ...counts)
})
const barWidth = count => `${Math.round(((Number(count) || 0) / maxPeakCount.value) * 100)}%`
const formatDate = value => String(value || '').slice(0, 10)
const formatTime = value => String(value || '').replace('T', ' ').slice(0, 16)

function statusLabel(status) {
  return ({
    BOOKED: 'Booked', CHECKED_IN: 'Checked in', TEMP_LEAVE: 'Temp leave',
    COMPLETED: 'Completed', NO_SHOW: 'No-show', CANCELLED: 'Cancelled',
  })[status] || status
}

async function loadAnalytics() {
  analyticsLoading.value = true
  try {
    analytics.value = await bookingApi.adminGetAnalytics()
  } catch (e) {
    emit('error', e)
  } finally {
    analyticsLoading.value = false
  }
}

async function loadRooms() {
  roomsLoading.value = true
  try {
    rooms.value = await bookingApi.adminListRooms() || []
  } catch (e) {
    emit('error', e)
  } finally {
    roomsLoading.value = false
  }
}

async function loadBookings() {
  bookingsLoading.value = true
  try {
    const data = await bookingApi.adminListBookings({
      status: filters.value.status || undefined,
      roomId: filters.value.roomId || undefined,
      date: filters.value.date || undefined,
      search: filters.value.search || undefined,
      page: bookingPage.value,
      pageSize: bookingPageSize,
    })
    bookings.value = data?.records || []
    bookingTotal.value = Number(data?.total ?? 0)
    bookingSummary.value = data?.summary || {}
  } catch (e) {
    emit('error', e)
  } finally {
    bookingsLoading.value = false
  }
}

async function loadRulesAndCredits() {
  try {
    const [rules, creditList] = await Promise.all([bookingApi.adminGetRules(), bookingApi.adminListCredits()])
    if (rules) ruleForm.value = { ...ruleForm.value, ...rules }
    credits.value = creditList || []
  } catch (e) {
    emit('error', e)
  }
}

async function loadFaults() {
  faultsLoading.value = true
  try {
    faults.value = await bookingApi.adminListFaults({
      status: faultFilters.value.status || undefined,
      severity: faultFilters.value.severity || undefined,
    }) || []
  } catch (e) {
    emit('error', e)
  } finally {
    faultsLoading.value = false
  }
}

function switchSubTab(id) {
  subTab.value = id
  if (id === 'analytics') loadAnalytics()
  else if (id === 'bookings') { loadRooms(); loadBookings() }
  else if (id === 'rooms') loadRooms()
  else if (id === 'faults') loadFaults()
  else if (id === 'rules') loadRulesAndCredits()
}

function applyBookingFilters() { bookingPage.value = 1; loadBookings() }
function resetBookingFilters() { filters.value = { status: '', roomId: '', date: '', search: '' }; bookingPage.value = 1; loadBookings() }
function changeBookingPage(p) { if (p >= 1 && p <= bookingTotalPages.value) { bookingPage.value = p; loadBookings() } }

function openBookingModal(mode, booking) {
  bookingModalReason.value = ''
  bookingModal.value = { mode, booking }
}

async function confirmBookingModal() {
  const modal = bookingModal.value
  if (!modal || submitting.value) return
  bookingModal.value = null
  submitting.value = true
  try {
    if (modal.mode === 'violation') {
      await bookingApi.adminMarkViolation(modal.booking.bookingId, { reason: bookingModalReason.value || undefined })
      emit('feedback', 'No-show violation recorded, seat released, and credit penalty applied.')
    } else {
      await bookingApi.adminCancelBooking(modal.booking.bookingId, { reason: bookingModalReason.value || undefined })
      emit('feedback', 'Booking force-cancelled and user notified.')
    }
    await Promise.all([loadBookings(), loadAnalytics(), loadRooms()])
    emit('rooms-changed')
  } catch (e) {
    emit('error', e)
  } finally {
    submitting.value = false
  }
}

async function createRoom() {
  if (submitting.value) return
  submitting.value = true
  try {
    await bookingApi.adminCreateRoom({
      roomCode: newRoom.value.roomCode,
      roomName: newRoom.value.roomName,
      capacity: Number(newRoom.value.capacity),
    })
    newRoom.value = { roomCode: '', roomName: '', capacity: 6 }
    emit('feedback', 'Room and seats created.')
    await loadRooms()
    emit('rooms-changed')
  } catch (e) {
    emit('error', e)
  } finally {
    submitting.value = false
  }
}

function startRoomEdit(room) {
  editingRoomId.value = room.roomId
  editRoomForm.value = { roomName: room.roomName, capacity: room.capacity }
}

async function saveRoomEdit(roomId) {
  if (submitting.value) return
  submitting.value = true
  try {
    await bookingApi.adminUpdateRoom(roomId, {
      roomName: editRoomForm.value.roomName,
      capacity: Number(editRoomForm.value.capacity),
    })
    editingRoomId.value = null
    emit('feedback', 'Room and seat count updated.')
    await loadRooms()
    emit('rooms-changed')
  } catch (e) {
    emit('error', e)
  } finally {
    submitting.value = false
  }
}

async function toggleRoomActive(room) {
  if (submitting.value) return
  submitting.value = true
  try {
    await bookingApi.adminUpdateRoom(room.roomId, { active: !room.active })
    emit('feedback', room.active ? 'Room disabled.' : 'Room enabled.')
    await loadRooms()
    emit('rooms-changed')
  } catch (e) {
    emit('error', e)
  } finally {
    submitting.value = false
  }
}

function toggleSeatManager(roomId) {
  expandedRoomId.value = expandedRoomId.value === roomId ? null : roomId
}

async function addSeat(roomId) {
  if (submitting.value) return
  submitting.value = true
  try {
    await bookingApi.adminAddSeat(roomId, { ...newSeatFlags.value })
    emit('feedback', 'Seat added and room capacity synced.')
    await loadRooms()
    emit('rooms-changed')
  } catch (e) {
    emit('error', e)
  } finally {
    submitting.value = false
  }
}

async function updateSeat(seatId, patch) {
  if (submitting.value) return
  submitting.value = true
  try {
    await bookingApi.adminUpdateSeat(seatId, patch)
    emit('feedback', 'Seat updated.')
    await loadRooms()
    emit('rooms-changed')
  } catch (e) {
    emit('error', e)
  } finally {
    submitting.value = false
  }
}

async function removeSeat(seatId) {
  if (submitting.value) return
  submitting.value = true
  try {
    await bookingApi.adminRemoveSeat(seatId)
    emit('feedback', 'Seat removed and room capacity synced.')
    await loadRooms()
    emit('rooms-changed')
  } catch (e) {
    emit('error', e)
  } finally {
    submitting.value = false
  }
}

async function saveRules() {
  if (submitting.value) return
  submitting.value = true
  try {
    ruleForm.value = await bookingApi.adminUpdateRules({ ...ruleForm.value })
    emit('feedback', 'Fairness rules updated.')
    emit('rooms-changed')
  } catch (e) {
    emit('error', e)
  } finally {
    submitting.value = false
  }
}

function openCreditModal(credit) {
  creditForm.value = { targetScore: 100, liftBan: true, reason: '' }
  creditModal.value = credit
}

async function confirmCreditAdjust() {
  if (!creditModal.value || submitting.value) return
  const targetAccountId = creditModal.value.accountId
  creditModal.value = null
  submitting.value = true
  try {
    await bookingApi.adminAdjustCredit({
      accountId: targetAccountId,
      targetScore: Number(creditForm.value.targetScore),
      liftBan: Boolean(creditForm.value.liftBan),
      reason: creditForm.value.reason || undefined,
    })
    emit('feedback', 'Account credit updated and user notified.')
    await loadRulesAndCredits()
  } catch (e) {
    emit('error', e)
  } finally {
    submitting.value = false
  }
}

function faultStatusLabel(status) {
  return ({ OPEN: 'Open', IN_PROGRESS: 'In progress', RESOLVED: 'Resolved' })[status] || status
}

function faultStatusClass(status) {
  return ({ OPEN: 'no_show', IN_PROGRESS: 'temp_leave', RESOLVED: 'booked' })[status] || 'completed'
}

async function startFaultRepair(fault, lockSeat) {
  if (submitting.value) return
  submitting.value = true
  try {
    await bookingApi.adminStartFault(fault.faultId, lockSeat)
    emit('feedback', lockSeat
      ? `Seat ${fault.seatCode} locked for maintenance and repair started.`
      : `Fault #${fault.faultId} moved to In progress.`)
    await Promise.all([loadFaults(), loadAnalytics(), loadRooms()])
    emit('rooms-changed')
  } catch (e) {
    emit('error', e)
  } finally {
    submitting.value = false
  }
}

function openResolveFaultModal(fault) {
  faultResolveForm.value = { resolutionNote: '', reopenSeat: true }
  faultResolveModal.value = fault
}

async function confirmResolveFault() {
  if (!faultResolveModal.value || submitting.value) return
  const target = faultResolveModal.value
  const payload = {
    resolutionNote: faultResolveForm.value.resolutionNote || undefined,
    reopenSeat: Boolean(faultResolveForm.value.reopenSeat),
  }
  faultResolveModal.value = null
  submitting.value = true
  try {
    const updated = await bookingApi.adminResolveFault(target.faultId, payload)
    const reopened = updated?.seatStatus === 'AVAILABLE'
    emit('feedback', reopened
      ? `Fault resolved and Seat ${target.seatCode} reopened for booking.`
      : `Fault resolved for Seat ${target.seatCode}.`)
    await Promise.all([loadFaults(), loadAnalytics(), loadRooms()])
    emit('rooms-changed')
  } catch (e) {
    emit('error', e)
  } finally {
    submitting.value = false
  }
}

onMounted(() => {
  loadAnalytics()
  loadRooms()
})

defineExpose({ reload: () => switchSubTab(subTab.value) })
</script>

<style scoped>
.admin-panel{flex:1;min-height:0;display:flex;flex-direction:column;gap:12px;border-top:1px solid #dce4eb;padding-top:14px}
.admin-subtabs{flex:0 0 auto;display:flex;gap:8px;flex-wrap:wrap}
.pill-btn{border:1px solid #cbd5df;border-radius:5px;padding:6px 12px;background:#fff;color:#334155;font-size:12px;font-weight:600;cursor:pointer}
.pill-btn.active{border-color:#157a67;background:#eaf5f1;color:#126653}
.admin-section{flex:1;min-height:0;display:flex;flex-direction:column;gap:12px}
.scroll-section{overflow-y:auto;padding-right:4px}
.kpi-grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(160px,1fr));gap:10px}
.kpi-card{border:1px solid #dce4eb;border-radius:6px;padding:10px 12px;background:#fafcfe;display:grid;gap:4px}
.kpi-card span{font-size:11px;color:#64748b}
.kpi-card strong{font-size:20px;color:#1e2938}
.analytics-grid{display:grid;grid-template-columns:minmax(0,1.4fr) minmax(260px,.9fr);gap:14px}
.panel-box{border:1px solid #e2e8ef;border-radius:6px;padding:12px;background:#fff;display:grid;gap:10px}
.panel-box h3{margin:0;font-size:14px;color:#1e2938}
.data-table{width:100%;border-collapse:collapse;font-size:12px}
.data-table th,.data-table td{text-align:left;padding:7px 8px;border-bottom:1px solid #e2e8ef}
.data-table th{color:#64748b;font-weight:600}
.bar-list{display:grid;gap:5px}
.bar-row{display:grid;grid-template-columns:44px 1fr 32px;align-items:center;gap:8px;font-size:11px}
.bar-track{height:8px;background:#eef2f6;border-radius:4px;overflow:hidden}
.bar-fill{height:100%;background:#157a67;border-radius:4px}
.bar-val{text-align:right;color:#475569;font-weight:600}
.audit-list,.admin-list{list-style:none;margin:0;padding:0}
.audit-list li{display:grid;gap:2px;padding:6px 0;border-bottom:1px solid #eef2f6;font-size:12px}
.audit-list time{font-size:11px;color:#64748b}
.admin-filters{flex:0 0 auto;display:grid;grid-template-columns:1fr 1.2fr 1fr 1.3fr auto;gap:10px;align-items:end}
.admin-filters label,.add-room-form label,.rules-grid label,.modal-field{display:grid;gap:5px;font-size:12px;color:#64748b}
.admin-filters select,.admin-filters input,.add-room-form input,.room-edit-row input,.rules-grid input,.modal-field input,.modal-field textarea{height:36px;min-width:0;padding:0 10px;border:1px solid #cbd5df;border-radius:5px;background:#fff;color:#1e2938;font:inherit}
.modal-field textarea{height:auto;padding:8px 10px}
.admin-filter-actions{display:flex;gap:8px}
.admin-table-wrap{flex:1;min-height:0;display:flex;flex-direction:column}
.admin-list{flex:1;min-height:0;overflow-y:auto;border-top:1px solid #e2e8ef}
.admin-list li{display:flex;align-items:center;justify-content:space-between;gap:12px;padding:8px 0;border-bottom:1px solid #e2e8ef}
.admin-row-main{display:grid;gap:3px;min-width:0}
.admin-row-main strong{font-size:13px;word-break:break-word}
.admin-row-main span{font-size:12px;color:#64748b;word-break:break-word}
.seat-badge{display:inline-block;margin-left:6px;padding:1px 6px;border-radius:3px;background:#eef4f8;color:#35506b;font-size:11px}
.booking-actions{display:flex;align-items:center;gap:8px;flex-wrap:wrap;flex-shrink:0}
.add-room-form{display:grid;grid-template-columns:1fr 1.6fr .8fr auto;gap:10px;align-items:end;padding:10px 12px;background:#f8fafc;border:1px solid #e2e8ef;border-radius:6px}
.room-cards{display:grid;gap:10px}
.room-card{border:1px solid #e2e8ef;border-radius:6px;padding:10px 12px;background:#fff;display:grid;gap:10px}
.room-card-head{display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap}
.room-edit-row{display:flex;align-items:center;gap:8px;width:100%;flex-wrap:wrap}
.room-code-tag{font-size:12px;font-weight:700;color:#35506b}
.room-edit-row input{flex:1;min-width:120px}
.room-edit-row .cap-input{flex:0 0 80px;min-width:80px}
.seat-manager{border-top:1px solid #e2e8ef;padding-top:10px;display:grid;gap:8px}
.seat-manager-bar{display:flex;align-items:center;justify-content:space-between;gap:8px;flex-wrap:wrap;font-size:12px;font-weight:600}
.add-seat-controls{display:flex;align-items:center;gap:10px;flex-wrap:wrap}
.inline-check{display:inline-flex;align-items:center;gap:4px;font-size:12px;color:#334155}
.admin-seat-grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(145px,1fr));gap:8px}
.admin-seat-item{border:1px solid #dce4eb;border-radius:5px;padding:8px;background:#fafcfe;display:grid;gap:6px}
.admin-seat-top{display:flex;align-items:center;justify-content:space-between;gap:4px;font-size:12px}
.ticket-tag{font-size:10px;padding:1px 5px;border-radius:3px;background:#fef3c7;color:#92400e}
.remove-seat-btn{border:0;background:transparent;color:#9b342b;font-size:15px;font-weight:700;cursor:pointer;line-height:1}
.remove-seat-btn:disabled{opacity:.35;cursor:not-allowed}
.admin-seat-item select{height:28px;border:1px solid #cbd5df;border-radius:4px;font-size:11px;padding:0 4px;background:#fff}
.seat-flag-toggles{display:flex;justify-content:space-between;gap:4px;font-size:11px}
.fault-filters{display:grid;grid-template-columns:1fr 1fr auto;gap:10px;align-items:end}
.fault-filters label{display:grid;gap:5px;font-size:12px;color:#64748b}
.fault-filters select{height:36px;padding:0 10px;border:1px solid #cbd5df;border-radius:5px;background:#fff;color:#1e2938;font:inherit}
.fault-list{list-style:none;margin:0;padding:0;display:grid;gap:10px}
.fault-card{border:1px solid #e2e8ef;border-radius:6px;padding:12px;background:#fff;display:flex;align-items:flex-start;justify-content:space-between;gap:12px;flex-wrap:wrap}
.fault-card-main{display:grid;gap:4px;min-width:0;flex:1}
.fault-card-head{display:flex;align-items:center;gap:6px;flex-wrap:wrap;font-size:13px}
.fault-title{margin:0;font-size:13px;font-weight:700;color:#1e2938}
.fault-desc{margin:0;font-size:12px;color:#475569;line-height:1.45}
.fault-meta,.fault-resolution{font-size:11px;color:#64748b}
.fault-resolution{color:#126653;font-weight:600}
.sev-badge{padding:2px 7px;border-radius:3px;font-size:11px;font-weight:700}
.sev-badge.minor{background:#fef3c7;color:#92400e}
.sev-badge.critical{background:#fee2e2;color:#991b1b}
.maint-tag{padding:2px 7px;border-radius:3px;font-size:11px;font-weight:600;background:#e2e8f0;color:#475569}
.rules-grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(170px,1fr));gap:10px}
.rules-actions{display:flex;justify-content:flex-end}
.primary-btn,.secondary-btn,.cancel,.danger-btn{border:1px solid #157a67;border-radius:4px;padding:6px 12px;font-size:12px;font-weight:600;cursor:pointer}
.primary-btn{background:#157a67;color:#fff}
.secondary-btn{background:#fff;border-color:#cbd5df;color:#334155}
.cancel{background:#fff;color:#a13e36;border-color:#d9aaa6}
.danger-btn{background:#a13e36;border-color:#a13e36;color:#fff}
.status{padding:3px 7px;border-radius:3px;font-size:11px;font-weight:600;background:#e7f3ef;color:#136b58}
.status.checked_in{background:#dbeafe;color:#1d4ed8}
.status.temp_leave{background:#fef3c7;color:#92400e}
.status.completed{background:#e8eef6;color:#335075}
.status.no_show{background:#fee2e2;color:#991b1b}
.status.cancelled{background:#f2f3f4;color:#717c88}
.pagination{display:flex;align-items:center;justify-content:space-between;padding-top:8px;font-size:12px;color:#5f7288}
.pagination button{border:1px solid #cbd5df;border-radius:4px;padding:4px 10px;background:#fff;cursor:pointer}
.pagination button:disabled{opacity:.45;cursor:not-allowed}
.state,.muted{font-size:13px;color:#64748b;padding:8px 0}
.modal-backdrop{position:fixed;inset:0;background:rgba(15,23,42,.45);display:grid;place-items:center;padding:16px;z-index:1000}
.modal-dialog{width:min(440px,100%);background:#fff;border-radius:8px;padding:20px;box-shadow:0 20px 45px rgba(15,23,42,.22);display:grid;gap:12px}
.modal-dialog h3{margin:0;font-size:17px}
.modal-text{margin:0;font-size:13px;line-height:1.5;color:#475569}
.modal-actions{display:flex;justify-content:flex-end;gap:10px}
@media(max-width:860px){
  .analytics-grid,.admin-filters,.add-room-form{grid-template-columns:1fr}
}
</style>
