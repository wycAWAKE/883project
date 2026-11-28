<template>
  <section class="courses-page">
    <router-link to="/home">← Back to home</router-link>
    <header>
      <p class="meta">M2 · LEARNING</p>
      <h1>{{ module.name }}</h1>
      <p>Discover courses with transparent interest matching and prerequisite checks.</p>
    </header>
    <p v-if="state.error" role="alert" class="error">
      {{ state.error }}
      <router-link
        v-if="state.status === 'expired'"
        to="/Login?reason=expired&amp;redirect=/courses"
        >Sign in again</router-link
      >
      <button v-else type="button" @click="reload">Reload</button>
    </p>
    <p v-if="state.loading" role="status">Loading course information…</p>
    <div class="workspace">
      <form class="panel" @submit.prevent="recommend">
        <h2>Find courses</h2>
        <p v-if="state.me">
          Signed in as <strong>{{ state.me.studentUsername }}</strong>
        </p>
        <label for="engine">Recommendation method</label>
        <select id="engine" v-model="engine" :disabled="state.loading">
          <option value="assisted">DeepSeek assisted</option>
          <option value="baseline">Original offline algorithm</option>
        </select>
        <small
          >DeepSeek sends your interest text and public course descriptions to its API. Do not
          include personal information. Offline mode sends nothing externally.</small
        >
        <label for="interests">Your interests</label>
        <textarea
          id="interests"
          v-model="interests"
          maxlength="500"
          required
          rows="3"
          placeholder="e.g. python programming, data analysis"
          :disabled="!state.me"
        />
        <label for="goals">Learning goals (optional)</label>
        <input
          id="goals"
          v-model="goals"
          maxlength="300"
          placeholder="e.g. algorithms and problem solving"
          :disabled="!state.me"
        />
        <label for="topK">Maximum recommendations</label
        ><select id="topK" v-model.number="topK">
          <option :value="1">1</option>
          <option :value="2">2</option>
          <option :value="3">3</option>
        </select>
        <button class="primary" :disabled="state.loading || !state.me || !interests.trim()">
          Get recommendations
        </button>
        <small
          >DeepSeek can interpret Chinese or English. Use English keywords for the original
          algorithm.</small
        >
        <h3>Completed courses</h3>
        <p>{{ state.me?.completed?.join(', ') || 'No completed courses recorded.' }}</p>
        <small>{{
          state.me?.completionNotice || 'Completion records are managed by staff, not by this form.'
        }}</small>
      </form>
      <section class="panel" aria-live="polite">
        <h2>Your recommendations</h2>
        <p v-if="state.mode" role="status">
          <strong>{{
            state.mode === 'LLM_ASSISTED'
              ? 'DeepSeek assisted'
              : state.mode === 'FALLBACK'
                ? 'Offline fallback'
                : state.mode === 'ELIGIBILITY_FILTER'
                  ? 'Eligibility check'
                  : 'Original algorithm'
          }}</strong
          ><span v-if="state.model"> · {{ state.model }}</span
          ><br />{{ state.modeMessage }}
        </p>
        <p v-if="['initial', 'ready'].includes(state.status)">
          Tell us what you want to study. We will suggest up to three eligible courses.
        </p>
        <p v-if="state.status === 'empty'">
          {{ state.mode === 'LLM_ASSISTED'
            ? 'No suitable courses were selected. Try different interests in Chinese or English.'
            : state.mode === 'ELIGIBILITY_FILTER'
              ? 'No courses currently meet the recorded prerequisite rules.'
              : 'No eligible matches. Try other English keywords.' }}
          Completed courses and courses with unmet or unverified prerequisites are excluded.
        </p>
        <article v-for="item in state.results" :key="item.course.code" class="course-card">
          <div class="meta">
            {{ item.course.code }} · {{ item.course.sourceYear }} archive<span
              v-if="state.mode !== 'LLM_ASSISTED'"
            >
              · {{ (item.score * 100).toFixed(1) }}% text match</span
            >
          </div>
          <h3>{{ item.course.title }}</h3>
          <p>{{ item.explanation }}</p>
          <p class="small">Instructors: {{ instructors(item.course) }}</p>
          <p class="small">Prerequisites: {{ prerequisites(item.course) }}</p>
          <a :href="source(item.course.sourceUrl)" target="_blank" rel="noopener noreferrer"
            >View original course ↗</a
          >
        </article>
      </section>
    </div>
    <details class="panel">
      <summary>Public course catalogue ({{ state.catalog.length }})</summary>
      <p>
        All prerequisite groups must be satisfied; alternatives within one group use OR.
        Review-required courses are excluded from automatic recommendations. Equivalent study or
        instructor permission requires staff review.
      </p>
      <label for="catalog-search">Search the catalogue</label
      ><input
        id="catalog-search"
        v-model="catalogSearch"
        placeholder="Course code, title or topic"
      />
      <p>
        {{ filteredCatalog.length }} matching courses ·
        {{ state.catalog.filter((c) => c.prerequisiteStatus !== 'review_required').length }} have
        checked prerequisite rules.
      </p>
      <div class="catalog">
        <article v-for="course in visibleCatalog" :key="course.code" class="course-card">
          <span class="meta">{{ course.code }} · {{ course.sourceYear }} archive</span>
          <h3>{{ course.title }}</h3>
          <p>{{ course.description }}</p>
          <p>Prerequisites: {{ prerequisites(course) }}</p>
          <small>{{ course.prerequisiteEvidence }}</small>
          <p>Instructors: {{ instructors(course) }}</p>
          <a :href="source(course.sourceUrl)" target="_blank" rel="noopener noreferrer"
            >Course source ↗</a
          >
          ·
          <a :href="source(course.syllabusUrl)" target="_blank" rel="noopener noreferrer"
            >Syllabus ↗</a
          >
        </article>
      </div>
      <button
        v-if="visibleCatalog.length < filteredCatalog.length"
        type="button"
        @click="catalogLimit += 20"
      >
        Show 20 more
      </button>
    </details>
    <section class="panel">
      <h2>Recent recommendation history</h2>
      <p v-if="state.historyError" role="alert">{{ state.historyError }}</p>
      <p v-if="!state.history.length">No saved recommendations yet.</p>
      <details v-for="entry in state.history" :key="entry.id" class="history">
        <summary>{{ entry.queryText }} · {{ entry.createdAt }}</summary>
        <small
          >{{ entry.mode || 'BASELINE' }}<span v-if="entry.model"> · {{ entry.model }}</span></small
        >
        <p v-if="!entry.results.length">No eligible matches for this query.</p>
        <p v-for="item in entry.results" :key="item.course.code">
          {{ item.course.code }} — {{ item.course.title }} · {{ item.explanation }}
        </p>
      </details>
      <small
        >Latest 20 requests for your account only. Profile and history persist in the
        database.</small
      >
    </section>
    <footer class="course-attribution">
      <small
        >Historical course data: MIT OpenCourseWare and the named instructors ·
        <a
          href="https://ocw.mit.edu/pages/privacy-and-terms-of-use/"
          target="_blank"
          rel="noopener noreferrer"
          >Source terms</a
        >
        ·
        <a
          href="https://creativecommons.org/licenses/by-nc-sa/4.0/"
          target="_blank"
          rel="noopener noreferrer"
          >CC BY-NC-SA 4.0</a
        ></small
      >
    </footer>
  </section>
</template>
<script setup>
import { onMounted, onBeforeUnmount, reactive, ref, computed, watch } from 'vue'
import { courseApi } from '../../api/courses.js'
import { createCourseModel } from '../../utils/courseModel.js'
defineProps({ module: { type: Object, required: true } })
const model = createCourseModel(courseApi, reactive),
  state = model.state
const interests = ref(''),
  goals = ref(''),
  topK = ref(3)
const engine = ref('assisted'),
  catalogSearch = ref(''),
  catalogLimit = ref(20)
const filteredCatalog = computed(() => {
  const q = catalogSearch.value.trim().toLowerCase()
  return state.catalog.filter((c) =>
    (c.code + ' ' + c.title + ' ' + c.topics).toLowerCase().includes(q),
  )
})
const visibleCatalog = computed(() => filteredCatalog.value.slice(0, catalogLimit.value))
watch(catalogSearch, () => {
  catalogLimit.value = 20
})
async function reload() {
  await model.load()
  if (state.me?.profile) {
    interests.value = state.me.profile.interests
    goals.value = state.me.profile.goals
  }
}
const recommend = () =>
  model.submit({
    interests: interests.value.trim(),
    goals: goals.value.trim(),
    topK: topK.value,
    mode: engine.value,
  })
function source(value) {
  try {
    const u = new URL(value)
    return u.protocol === 'https:' && u.hostname === 'ocw.mit.edu' ? u.href : undefined
  } catch {
    return undefined
  }
}
function instructors(course) {
  try {
    return JSON.parse(course.instructorsJson).join(', ')
  } catch {
    return 'See original course page'
  }
}
function prerequisites(course) {
  return course.prerequisiteStatus === 'review_required'
    ? 'Staff review required'
    : course.prerequisiteGroups.length
      ? course.prerequisiteGroups.map((g) => '(' + g.join(' OR ') + ')').join(' AND ')
      : 'No formal course prerequisites'
}
onMounted(reload)
onBeforeUnmount(() => model.dispose())
</script>
<style scoped>
.courses-page {
  max-width: 1250px;
  margin: auto;
  padding: 24px;
  color: #25354c;
}
header {
  margin: 24px 0;
}
h1 {
  font-size: 30px;
  margin: 5px 0 12px;
}
h2 {
  font-size: 21px;
  margin: 0 0 18px;
}
h3 {
  font-size: 17px;
  margin: 10px 0;
}
p {
  line-height: 1.65;
}
.meta {
  font-size: 12px;
  font-weight: 600;
  color: #526b8d;
}
.course-attribution {
  padding: 4px 0 12px;
  color: #5b6c84;
}
.workspace {
  display: grid;
  grid-template-columns: minmax(280px, 1fr) minmax(300px, 1.7fr);
  gap: 22px;
}
.panel {
  background: white;
  border: 1px solid #dce4ef;
  border-radius: 12px;
  padding: 24px;
  margin-bottom: 22px;
  min-width: 0;
}
label {
  display: block;
  font-weight: 600;
  font-size: 14px;
  margin: 20px 0 8px;
}
input,
textarea,
select {
  width: 100%;
  box-sizing: border-box;
  border: 1px solid #aebed1;
  border-radius: 6px;
  padding: 11px;
  font: inherit;
}
textarea {
  resize: vertical;
}
button {
  cursor: pointer;
  padding: 10px 15px;
  border: 1px solid #b7c8df;
  border-radius: 6px;
  background: white;
}
.primary {
  display: block;
  background: #285eb6;
  color: white;
  border: none;
  margin: 22px 0;
  width: 100%;
  font-weight: 600;
}
button:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}
.course-card {
  border-top: 1px solid #e0e7f0;
  padding: 18px 0;
}
.course-card:first-of-type {
  border-top: 0;
}
.small,
small {
  font-size: 12px;
  color: #5b6c84;
  line-height: 1.6;
}
.catalog {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 24px;
}
.catalog p {
  font-size: 13px;
}
.history {
  padding: 12px 0;
  border-top: 1px solid #e0e7f0;
}
summary {
  cursor: pointer;
  font-weight: 600;
}
a {
  color: #245ab2;
}
.error {
  color: #9c2424;
  background: #fff0ef;
  padding: 14px;
}
:focus-visible {
  outline: 3px solid #89aee9;
  outline-offset: 2px;
}
@media (max-width: 800px) {
  .workspace,
  .catalog {
    grid-template-columns: 1fr;
  }
  .courses-page {
    padding: 16px;
  }
  .panel {
    padding: 18px;
  }
  h1 {
    font-size: 25px;
  }
}
</style>
