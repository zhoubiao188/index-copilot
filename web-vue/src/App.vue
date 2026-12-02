<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'

const demo = ref(null)
const sql = ref('')
const steps = ref([])
const view = ref(null)
const running = ref(false)
const error = ref('')
const analysisId = ref('')
const approver = ref('vue-console')
const note = ref('已在影子库复核执行计划与 p95，同意上线')
const copied = ref(false)
let source = null

const statusLabel = computed(() => {
  const map = {
    QUEUED: '排队中',
    RUNNING: '诊断中',
    AWAITING_APPROVAL: '等待审批',
    APPROVED: '已批准',
    REJECTED_BY_USER: '已驳回',
    NO_IMPROVEMENT: '不建议修改',
    BLOCKED: '已拦截',
    FAILED: '失败'
  }
  return map[view.value?.status || (running.value ? 'RUNNING' : '')] || '待命'
})

const statusClass = computed(() => (view.value?.status || (running.value ? 'RUNNING' : 'IDLE')).toLowerCase())

const improvement = computed(() => {
  if (!view.value?.before || !view.value?.after) return null
  return ((view.value.before.p95Ms - view.value.after.p95Ms) / view.value.before.p95Ms) * 100
})

onMounted(async () => {
  try {
    const response = await fetch('/api/demo')
    if (!response.ok) throw new Error(await response.text())
    demo.value = await response.json()
    sql.value = demo.value.sql
  } catch (e) {
    error.value = '演示接口不可用，请确认 gateway 和 advisor-service 已启动。' + e.message
  }
})

onUnmounted(() => source?.close())

async function run() {
  if (running.value) return
  error.value = ''
  view.value = null
  steps.value = []
  running.value = true
  source?.close()
  try {
    const response = await fetch('/api/analyses', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ sql: sql.value })
    })
    if (!response.ok) throw new Error(await response.text())
    const created = await response.json()
    analysisId.value = created.id
    source = new EventSource(`/api/analyses/${created.id}/events`)
    source.addEventListener('step', event => {
      steps.value.push(JSON.parse(event.data))
    })
    source.addEventListener('done', event => {
      view.value = JSON.parse(event.data)
      running.value = false
      source?.close()
    })
    source.onerror = async () => {
      if (!running.value) return
      source?.close()
      try {
        const fallback = await fetch(`/api/analyses/${created.id}`)
        view.value = await fallback.json()
      } catch (e) {
        error.value = '事件流中断，且无法回读分析结果：' + e.message
      } finally {
        running.value = false
      }
    }
  } catch (e) {
    running.value = false
    error.value = '提交失败：' + e.message
  }
}

async function decide(kind) {
  if (!view.value) return
  error.value = ''
  try {
    const response = await fetch(`/api/analyses/${view.value.id}/${kind}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ approver: approver.value, note: note.value })
    })
    if (!response.ok) throw new Error(await response.text())
    view.value = await response.json()
  } catch (e) {
    error.value = '审批失败：' + e.message
  }
}

async function copyDdl() {
  if (!view.value?.productionDdl) return
  await navigator.clipboard.writeText(view.value.productionDdl)
  copied.value = true
  setTimeout(() => (copied.value = false), 1500)
}

function fmt(value) {
  return value === null || value === undefined ? '—' : Number(value).toFixed(3)
}

function stepTone(status) {
  return (status || '').toLowerCase()
}
</script>

<template>
  <div class="shell">
    <header class="topbar">
      <div class="brand">
        <div class="brand-mark">IC</div>
        <div>
          <div class="brand-name">Index Copilot</div>
          <div class="brand-sub">慢查询索引顾问 · 影子库实测 · 人工审批</div>
        </div>
      </div>
      <div class="top-meta">
        <span class="pill" :class="statusClass">{{ statusLabel }}</span>
        <a class="ghost-link" href="https://github.com/zhoubiao188/index-copilot" target="_blank" rel="noreferrer">
          github / index-copilot
        </a>
      </div>
    </header>

    <main class="grid">
      <section class="panel query-panel">
        <div class="panel-head">
          <span class="eyebrow">01 / INPUT</span>
          <h1>先让慢查询<b>说清楚</b>它慢在哪</h1>
          <p>
            只接受单表 SELECT。Agent 会读取真实表结构、在影子库跑 EXPLAIN 与 p95 基线，
            再让候选索引逐个接受实测。模型只提名，不拍板。
          </p>
        </div>

        <label class="field-label" for="sql">慢查询 SQL</label>
        <textarea id="sql" v-model="sql" spellcheck="false" :disabled="running" />

        <div class="query-actions">
          <button class="primary" :disabled="running || !sql.trim()" @click="run">
            <span v-if="running" class="spinner"></span>
            {{ running ? '诊断中…' : '运行诊断' }}
          </button>
          <span v-if="demo" class="hint">影子库 {{ demo.seededRows.toLocaleString() }} 行 · 只读</span>
        </div>

        <div v-if="error" class="alert">{{ error }}</div>

        <div class="guardrails">
          <div class="guardrails-title">硬约束</div>
          <ul>
            <li>单表 SELECT，拒绝注释、多语句、子查询、JOIN、OR</li>
            <li>索引名与列名由服务端校验后生成，模型不能拼 DDL</li>
            <li>CREATE INDEX 只发生在影子库，测完立即删除</li>
            <li>生产 DDL 停在审批门，本进程没有生产连接</li>
          </ul>
        </div>

        <div class="flow">
          <span>SQL Guard</span><i></i><span>Schema</span><i></i><span>EXPLAIN</span><i></i>
          <span>p95</span><i></i><span>Shadow Index</span><i></i><span>Approve</span>
        </div>
      </section>

      <section class="panel result-panel">
        <div class="result-head">
          <div>
            <span class="eyebrow">02 / EVIDENCE</span>
            <h2>每一步都留下证据</h2>
          </div>
          <span v-if="analysisId" class="mono tiny">{{ analysisId.slice(0, 8) }}</span>
        </div>

        <div v-if="!steps.length && !view" class="empty">
          <div class="empty-orbit"></div>
          <p>运行一条慢查询，时间线会在这里展开。</p>
          <span>SQL → 结构 → 计划 → 基线 → 候选 → 实测 → 审批</span>
        </div>

        <ol v-else class="timeline">
          <li v-for="step in steps" :key="step.id" :class="stepTone(step.status)">
            <div class="step-dot"></div>
            <div class="step-body">
              <div class="step-top">
                <span class="step-tool">{{ step.tool }}</span>
                <span class="step-status">{{ step.status }}</span>
                <span class="step-time">{{ step.durationMs }} ms</span>
              </div>
              <p>{{ step.summary }}</p>
            </div>
          </li>
          <li v-if="running" class="running">
            <div class="step-dot"></div>
            <div class="step-body"><p>Agent 正在执行下一步…</p></div>
          </li>
        </ol>

        <template v-if="view">
          <div class="status-banner" :class="statusClass">
            <strong>{{ statusLabel }}</strong>
            <span>{{ view.summary || view.error }}</span>
          </div>

          <div v-if="view.before" class="metrics">
            <div class="metric">
              <span>修改前 p95</span>
              <strong>{{ fmt(view.before.p95Ms) }}<small>ms</small></strong>
              <em>{{ view.before.rows }} rows · {{ view.before.runs }} samples</em>
            </div>
            <div class="metric accent">
              <span>修改后 p95</span>
              <strong>{{ view.after ? fmt(view.after.p95Ms) : '—' }}<small>ms</small></strong>
              <em v-if="improvement !== null">下降 {{ improvement.toFixed(1) }}%</em>
              <em v-else>未采纳候选</em>
            </div>
            <div class="metric">
              <span>推荐索引</span>
              <strong class="index-name">{{ view.winnerIndex || '—' }}</strong>
              <em>{{ view.winnerColumns?.join(' → ') || '无' }}</em>
            </div>
          </div>

          <div v-if="view.candidates?.length" class="candidates">
            <div class="section-label">候选对比</div>
            <div v-for="candidate in view.candidates" :key="candidate.indexName" class="candidate">
              <div class="candidate-main">
                <code>{{ candidate.indexName }}</code>
                <span class="tag" :class="candidate.status.toLowerCase()">{{ candidate.status }}</span>
              </div>
              <div class="candidate-bar">
                <div :style="{ width: Math.max(0, Math.min(100, candidate.improvementPercent)) + '%' }"></div>
              </div>
              <div class="candidate-meta">
                <span>{{ candidate.improvementPercent }}%</span>
                <span>{{ candidate.usedIndex ? '计划已使用' : '计划未使用' }}</span>
                <span>{{ candidate.detail }}</span>
              </div>
            </div>
          </div>

          <div v-if="view.productionDdl" class="ddl-block">
            <div class="ddl-head">
              <span>生产 DDL（未执行）</span>
              <button class="mini" @click="copyDdl">{{ copied ? '已复制' : '复制' }}</button>
            </div>
            <pre>{{ view.productionDdl }}</pre>
            <div class="rollback">回滚：{{ view.rollbackDdl }}</div>
          </div>

          <div v-if="view.status === 'AWAITING_APPROVAL'" class="approve-box">
            <div class="section-label">人工审批门</div>
            <div class="approve-fields">
              <input v-model="approver" placeholder="审批人" />
              <input v-model="note" placeholder="审批备注" />
            </div>
            <div class="approve-actions">
              <button class="primary" @click="decide('approve')">批准 DDL</button>
              <button class="secondary" @click="decide('reject')">驳回</button>
            </div>
          </div>

          <div v-else-if="view.approval?.status !== 'PENDING'" class="approval-note">
            审批状态：{{ view.approval.status }} · {{ view.approval.approver }} · {{ view.approval.note }}
          </div>
        </template>
      </section>
    </main>

    <footer class="footer">
      <span>Index Copilot · Spring Boot 3.5 · Spring Cloud Gateway · Vue 3</span>
      <span>LLM 只提名，规则校验，影子库实测，人审批。</span>
    </footer>
  </div>
</template>
