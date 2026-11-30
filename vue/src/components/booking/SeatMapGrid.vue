<template>
  <section v-if="seats.length" class="seat-map-card" aria-label="Seat picker">
    <div class="seat-map-head">
      <div>
        <strong>Seat map · {{ activeSlot || 'Choose a slot' }}</strong>
        <span class="seat-summary">{{ freeAvailableCount }} / {{ availableSeatCount }} seats free</span>
      </div>
      <div class="seat-filters">
        <button
          v-for="filter in filterOptions"
          :key="filter.id"
          type="button"
          :class="['chip-btn', { active: seatFilter === filter.id }]"
          @click="seatFilter = filter.id"
        >
          {{ filter.label }}
        </button>
      </div>
    </div>

    <div class="seat-legend">
      <span><i class="dot free" />Available</span>
      <span><i class="dot selected" />Selected</span>
      <span><i class="dot mine" />Yours</span>
      <span><i class="dot busy" />Occupied</span>
      <span><i class="dot minor" />Minor issue (!)</span>
      <span><i class="dot maint" />Maintenance</span>
    </div>

    <div class="seat-grid" role="listbox" aria-label="Seats in selected room">
      <button
        v-for="seat in filteredSeats"
        :key="seat.seatId"
        type="button"
        role="option"
        :aria-selected="selectedSeatId === seat.seatId"
        :title="seatTooltip(seat)"
        :class="['seat-tile', seatStateClass(seat), { selected: selectedSeatId === seat.seatId }]"
        :disabled="seatState(seat) === 'disabled'"
        @click="$emit('select-seat', seat)"
      >
        <span
          v-if="seat.status === 'AVAILABLE' && Number(seat.minorFaultCount || 0) > 0"
          class="minor-badge"
          aria-label="Minor issue reported"
        >!</span>
        <span class="seat-code">{{ seat.seatCode }}</span>
        <span class="seat-tags">
          <span v-if="seat.hasPower" title="Power outlet">⚡</span>
          <span v-if="seat.nearWindow" title="Near window">🪟</span>
        </span>
        <span class="seat-state-label">{{ seatStateLabel(seat) }}</span>
      </button>
    </div>

    <div v-if="selectedSeat" class="seat-action-bar">
      <div class="selected-info">
        <strong>Seat {{ selectedSeat.seatCode }}</strong>
        <span>
          {{ selectedSeat.hasPower ? 'Power' : 'No power' }} ·
          {{ selectedSeat.nearWindow ? 'Window' : 'Inner' }} ·
          {{ seatStateLabel(selectedSeat) }}
        </span>
        <span
          v-if="selectedSeat.status === 'AVAILABLE' && Number(selectedSeat.minorFaultCount || 0) > 0"
          class="minor-warning-note"
        >
          ! Minor issue: {{ selectedSeat.minorFaultSummary }} (still bookable)
        </span>
        <span
          v-else-if="selectedSeat.status === 'MAINTENANCE' && selectedSeat.criticalFaultSummary"
          class="maint-reason-note"
        >
          Under maintenance: {{ selectedSeat.criticalFaultSummary }}
        </span>
      </div>
      <div class="seat-action-btns">
        <button
          v-if="canBookSelected"
          type="button"
          class="book-seat-btn"
          :disabled="submitting || loading"
          @click="$emit('book-seat', selectedSeat)"
        >
          Book {{ selectedSeat.seatCode }}
        </button>
        <button
          v-else-if="selectedSeat.status === 'MAINTENANCE'"
          type="button"
          class="maint-disabled-btn"
          disabled
        >
          Maintenance
        </button>
        <button
          v-if="selectedSeat.status === 'AVAILABLE'"
          type="button"
          class="fault-btn"
          :disabled="submitting"
          @click="$emit('report-fault', selectedSeat)"
        >
          Report fault
        </button>
      </div>
    </div>

    <div v-if="showWaitlistAction" class="waitlist-bar">
      <span>All seats in {{ activeSlot }} are currently occupied.</span>
      <button type="button" class="waitlist-btn" :disabled="submitting" @click="$emit('join-waitlist', activeSlot)">
        Join waitlist
      </button>
    </div>
  </section>
</template>

<script setup>
import { computed, ref } from 'vue'

const props = defineProps({
  seats: { type: Array, default: () => [] },
  activeSlot: { type: String, default: '' },
  slotOccupancy: { type: Object, default: () => ({}) },
  selectedSeatId: { type: Number, default: null },
  slotBlocked: { type: Boolean, default: false },
  isSlotPast: { type: Boolean, default: false },
  isBookedByMe: { type: Boolean, default: false },
  isBusyElsewhere: { type: Boolean, default: false },
  submitting: { type: Boolean, default: false },
  loading: { type: Boolean, default: false },
})

defineEmits(['select-seat', 'book-seat', 'report-fault', 'join-waitlist'])

const seatFilter = ref('all')
const filterOptions = [
  { id: 'all', label: 'All' },
  { id: 'power', label: 'Power' },
  { id: 'window', label: 'Window' },
  { id: 'free', label: 'Free only' },
]

const occupancyBySeat = computed(() => {
  const map = new Map()
  const list = props.slotOccupancy?.[props.activeSlot] || []
  for (const item of list) {
    if (item?.seatId != null) map.set(Number(item.seatId), item)
  }
  return map
})

function seatState(seat) {
  if (seat.status === 'MAINTENANCE') return 'maintenance'
  if (seat.status === 'DISABLED') return 'disabled'
  const occ = occupancyBySeat.value.get(Number(seat.seatId))
  if (occ?.isMine) return 'mine'
  if (occ) return 'occupied'
  return 'free'
}

function seatStateClass(seat) {
  return seatState(seat)
}

function seatStateLabel(seat) {
  const st = seatState(seat)
  if (st === 'mine') return 'Yours'
  if (st === 'occupied') return 'Occupied'
  if (st === 'maintenance') return 'Maint.'
  if (st === 'disabled') return 'Disabled'
  return 'Free'
}

function seatTooltip(seat) {
  if (seat.status === 'MAINTENANCE') {
    return seat.criticalFaultSummary
      ? `Seat ${seat.seatCode}: Under maintenance (${seat.criticalFaultSummary})`
      : `Seat ${seat.seatCode}: Under maintenance`
  }
  if (Number(seat.minorFaultCount || 0) > 0 && seat.minorFaultSummary) {
    return `Seat ${seat.seatCode}: Minor issue reported — ${seat.minorFaultSummary} (still bookable)`
  }
  return `Seat ${seat.seatCode}`
}

const availableSeatCount = computed(() => props.seats.filter(s => s.status === 'AVAILABLE').length)
const freeAvailableCount = computed(() => props.seats.filter(s => seatState(s) === 'free').length)

const filteredSeats = computed(() => {
  return props.seats.filter(seat => {
    if (seatFilter.value === 'power') return Boolean(seat.hasPower)
    if (seatFilter.value === 'window') return Boolean(seat.nearWindow)
    if (seatFilter.value === 'free') return seatState(seat) === 'free'
    return true
  })
})

const selectedSeat = computed(() =>
  props.seats.find(s => Number(s.seatId) === Number(props.selectedSeatId)) || null)

const canBookSelected = computed(() =>
  Boolean(selectedSeat.value && seatState(selectedSeat.value) === 'free' && !props.slotBlocked && !props.isSlotPast))

const showWaitlistAction = computed(() =>
  Boolean(props.activeSlot && availableSeatCount.value > 0 && freeAvailableCount.value === 0
    && !props.isSlotPast && !props.isBookedByMe && !props.isBusyElsewhere))
</script>

<style scoped>
.seat-map-card{flex:0 0 auto;border:1px solid #dce4eb;border-radius:6px;padding:10px 12px;background:#fafcfe;margin-bottom:10px;display:grid;gap:8px}
.seat-map-head{display:flex;align-items:center;justify-content:space-between;gap:8px;flex-wrap:wrap}
.seat-map-head strong{font-size:13px;color:#1e2938;margin-right:8px}
.seat-summary{font-size:12px;color:#5f7288}
.seat-filters{display:flex;gap:6px;flex-wrap:wrap}
.chip-btn{border:1px solid #cbd5df;background:#fff;color:#475569;border-radius:4px;padding:3px 8px;font-size:11px;font-weight:600;cursor:pointer}
.chip-btn.active{border-color:#157a67;background:#eaf5f1;color:#126653}
.seat-legend{display:flex;gap:12px;flex-wrap:wrap;font-size:11px;line-height:1.4;color:#64748b}
.seat-legend span{display:inline-flex;align-items:center;gap:4px}
.dot{width:9px;height:9px;border-radius:2px;display:inline-block;border:1px solid #cbd5df}
.dot.free{background:#fff;border-color:#157a67}
.dot.selected{background:#157a67;border-color:#157a67}
.dot.mine{background:#d1fae5;border-color:#059669}
.dot.busy{background:#f1f5f9;border-color:#cbd5df}
.dot.minor{background:#f59e0b;border-color:#d97706}
.dot.maint{background:#cbd5e1;border-color:#94a3b8}
.seat-grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(76px,1fr));gap:6px;max-height:148px;overflow-y:auto;padding-right:2px}
.seat-tile{position:relative;border:1px solid #cbd5df;border-radius:5px;padding:6px 4px;background:#fff;display:grid;gap:2px;justify-items:center;cursor:pointer;color:#1e2938}
.seat-tile.free{border-color:#84c5b5}
.seat-tile.selected{border-color:#157a67;background:#157a67;color:#fff}
.seat-tile.selected .seat-state-label{color:#e6fffa}
.seat-tile.mine{background:#e7f3ef;border-color:#157a67}
.seat-tile.occupied{background:#f1f5f9;color:#64748b}
.seat-tile.maintenance{background:#e2e8f0;border-color:#94a3b8;color:#64748b}
.seat-tile.maintenance.selected{background:#cbd5e1;border-color:#64748b;color:#334155}
.seat-tile.maintenance.selected .seat-state-label{color:#475569}
.seat-tile.disabled{background:#f1f5f9;color:#94a3b8;cursor:not-allowed;opacity:.65}
.minor-badge{position:absolute;top:3px;right:4px;width:15px;height:15px;border-radius:999px;background:#f59e0b;color:#fff;font-size:10px;font-weight:800;line-height:15px;text-align:center;box-shadow:0 0 0 1px #fff}
.seat-code{font-size:12px;font-weight:700}
.seat-tags{font-size:10px;min-height:13px}
.seat-state-label{font-size:10px;color:#64748b}
.seat-action-bar,.waitlist-bar{display:flex;align-items:center;justify-content:space-between;gap:10px;padding-top:6px;border-top:1px solid #e2e8ef;flex-wrap:wrap}
.selected-info{display:grid;gap:2px}
.selected-info strong{font-size:12px}
.selected-info span,.waitlist-bar span{font-size:11px;color:#64748b}
.selected-info .minor-warning-note{color:#b45309;font-weight:600}
.selected-info .maint-reason-note{color:#64748b;font-weight:600}
.seat-action-btns{display:flex;gap:8px}
.book-seat-btn{border:1px solid #157a67;background:#157a67;color:#fff;border-radius:4px;padding:5px 12px;font-size:12px;font-weight:600;cursor:pointer}
.maint-disabled-btn{border:1px solid #cbd5e1;background:#e2e8f0;color:#64748b;border-radius:4px;padding:5px 12px;font-size:12px;font-weight:600;cursor:not-allowed}
.fault-btn{border:1px solid #d97706;background:#fffbeb;color:#92400e;border-radius:4px;padding:5px 10px;font-size:12px;font-weight:600;cursor:pointer}
.waitlist-btn{border:1px solid #335075;background:#eef4f8;color:#1e3a5f;border-radius:4px;padding:5px 12px;font-size:12px;font-weight:600;cursor:pointer}
.book-seat-btn:disabled,.fault-btn:disabled,.waitlist-btn:disabled{opacity:.55;cursor:not-allowed}
</style>
