import { useEffect, useMemo, useRef, useState } from 'react'

const STATUS_TEXT = {
  QUEUED: '排队中',
  RUNNING: '诊断中',
  AWAITING_APPROVAL: '等待审批',
  APPROVED: '已批准',
  REJECTED_BY_USER: '已驳回',
  NO_IMPROVEMENT: '不建议修改',
  BLOCKED: '已拦截',
  FAILED: '失败'
}

function App() {
  const [demo, setDemo] = useState(null)
  const [sql, setSql] = useState('')
  const [steps, setSteps] = useState([])
  const [view, setView] = useState(null)
  const [running, setRunning] = useState(false)
  const [error, setError] = useState('')
  const [analysisId, setAnalysisId] = useState('')
  const [approver, setApprover] = useState('react-console')
  const [note, setNote] = useState('shadow lab verified: p95 and plan reviewed')
  const [copied, setCopied] = useState(false)
  const sourceRef = useRef(null)

  useEffect(() => {
    let active = true
    fetch('/api/demo')
      .then(async response => {
        if (!response.ok) throw new Error(await response.text())
        return response.json()
      })
      .then(data => {
        if (!active) return
        setDemo(data)
        setSql(data.sql)
      })
      .catch(e => active && setError('演示接口不可用，请确认 gateway 和 advisor-service 已启动。' + e.message))
    return () => {
      active = false
      sourceRef.current?.close()
    }
  }, [])

  const improvement = useMemo(() => {
    if (!view?.before || !view?.after) return null
    return ((view.before.p95Ms - view.after.p95Ms) / view.before.p95Ms) * 100
  }, [view])

  const status = view?.status || (running ? 'RUNNING' : 'IDLE')

  async function run() {
    if (running) return
    setError('')
    setView(null)
    setSteps([])
    setRunning(true)
    sourceRef.current?.close()
    try {
      const response = await fetch('/api/analyses', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ sql })
      })
      if (!response.ok) throw new Error(await response.text())
      const created = await response.json()
      setAnalysisId(created.id)
      const source = new EventSource(`/api/analyses/${created.id}/events`)
      sourceRef.current = source
      source.addEventListener('step', event => {
        setSteps(previous => [...previous, JSON.parse(event.data)])
      })
      source.addEventListener('done', event => {
        setView(JSON.parse(event.data))
        setRunning(false)
        source.close()
      })
      source.onerror = async () => {
        source.close()
        try {
          const fallback = await fetch(`/api/analyses/${created.id}`)
          setView(await fallback.json())
        } catch (e) {
          setError('事件流中断，且无法回读结果：' + e.message)
        } finally {
          setRunning(false)
        }
      }
    } catch (e) {
      setRunning(false)
      setError('提交失败：' + e.message)
    }
  }

  async function decide(kind) {
    if (!view) return
    setError('')
    try {
      const response = await fetch(`/api/analyses/${view.id}/${kind}`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ approver, note })
      })
      if (!response.ok) throw new Error(await response.text())
      setView(await response.json())
    } catch (e) {
      setError('审批失败：' + e.message)
    }
  }

  async function copyDdl() {
    if (!view?.productionDdl) return
    await navigator.clipboard.writeText(view.productionDdl)
    setCopied(true)
    setTimeout(() => setCopied(false), 1500)
  }

  return (
    <div className="app">
      <header className="masthead">
        <div className="logo">
          <span className="logo-icon">IC</span>
          <div>
            <div className="logo-title">Index Copilot</div>
            <div className="logo-sub">React evidence ledger · shadow-lab first</div>
          </div>
        </div>
        <div className="mast-right">
          <span className={`status-chip ${String(status).toLowerCase()}`}>{STATUS_TEXT[status] || '待命'}</span>
          <a href="https://github.com/zhoubiao188/index-copilot" target="_blank" rel="noreferrer">
            github / zhoubiao188
          </a>
        </div>
      </header>

      <section className="hero">
        <div>
          <div className="kicker">SLOW QUERY / INDEX EVIDENCE</div>
          <h1>索引建议不是聊天记录，<br /><span>是一份可以复核的实验报告。</span></h1>
          <p>
            LLM 只负责提名候选索引。服务端做列白名单与 DDL 校验，
            MySQL 影子库负责 EXPLAIN 和 p95 实测，最后停在人工审批门。
          </p>
        </div>
        <div className="hero-facts">
          <div><b>{demo ? demo.seededRows.toLocaleString() : '—'}</b><span>shadow rows</span></div>
          <div><b>2</b><span>frontends</span></div>
          <div><b>0</b><span>prod connections</span></div>
        </div>
      </section>

      <main className="layout">
        <section className="card composer">
          <div className="card-head">
            <span className="step-no">01</span>
            <div>
              <h2>输入慢查询</h2>
              <p>单表 SELECT · 只读 · 可复现</p>
            </div>
          </div>

          <textarea
            value={sql}
            onChange={event => setSql(event.target.value)}
            spellCheck="false"
            disabled={running}
            aria-label="慢查询 SQL"
          />

          <div className="composer-actions">
            <button className="btn primary" onClick={run} disabled={running || !sql.trim()}>
              {running ? '诊断中…' : '运行诊断'}
            </button>
            <span className="muted">{demo ? `${demo.seededRows.toLocaleString()} rows in shadow lab` : 'loading demo…'}</span>
          </div>

          {error && <div className="error">{error}</div>}

          <div className="rules">
            <div className="rules-title">Safety rails</div>
            <div className="rule"><i /> 拒绝写操作、注释、多语句、子查询、JOIN、OR</div>
            <div className="rule"><i /> 索引 DDL 由服务端按校验后的列名生成</div>
            <div className="rule"><i /> CREATE INDEX 只发生在影子库，测完即删</div>
            <div className="rule"><i /> 审批只输出 DDL，不在本进程执行生产变更</div>
          </div>

          <div className="pipeline">
            <span>guard</span><b>›</b><span>schema</span><b>›</b><span>explain</span><b>›</b>
            <span>bench</span><b>›</b><span>shadow</span><b>›</b><span>approve</span>
          </div>
        </section>

        <section className="card ledger">
          <div className="card-head">
            <span className="step-no">02</span>
            <div>
              <h2>证据账本</h2>
              <p>Tool call → plan / latency / decision</p>
            </div>
            {analysisId && <code className="run-id">{analysisId.slice(0, 8)}</code>}
          </div>

          {!steps.length && !view ? (
            <div className="placeholder">
              <div className="ring" />
              <p>运行后，工具调用会按时间顺序落到这里。</p>
              <span>每条结论都能追溯到一次 EXPLAIN 或一次基准测试。</span>
            </div>
          ) : (
            <div className="timeline">
              {steps.map(step => (
                <div className={`event ${step.status.toLowerCase()}`} key={step.id}>
                  <span className="event-dot" />
                  <div className="event-card">
                    <div className="event-top">
                      <code>{step.tool}</code>
                      <span>{step.status}</span>
                      <em>{step.durationMs} ms</em>
                    </div>
                    <p>{step.summary}</p>
                  </div>
                </div>
              ))}
              {running && (
                <div className="event running">
                  <span className="event-dot" />
                  <div className="event-card"><p>Agent 正在执行下一步…</p></div>
                </div>
              )}
            </div>
          )}

          {view && (
            <>
              <div className={`verdict ${String(view.status).toLowerCase()}`}>
                <strong>{STATUS_TEXT[view.status] || view.status}</strong>
                <span>{view.summary || view.error}</span>
              </div>

              {view.before && (
                <div className="stats">
                  <div className="stat">
                    <span>p95 before</span>
                    <b>{view.before.p95Ms}<small>ms</small></b>
                    <em>{view.before.rows} rows returned</em>
                  </div>
                  <div className="stat good">
                    <span>p95 after</span>
                    <b>{view.after ? view.after.p95Ms : '—'}<small>ms</small></b>
                    <em>{improvement !== null ? `${improvement.toFixed(1)}% faster` : 'no candidate accepted'}</em>
                  </div>
                  <div className="stat">
                    <span>winner</span>
                    <b className="winner">{view.winnerIndex || '—'}</b>
                    <em>{view.winnerColumns?.join(' + ') || 'none'}</em>
                  </div>
                </div>
              )}

              {view.candidates?.length > 0 && (
                <div className="candidate-table">
                  <div className="table-head">
                    <span>candidate</span><span>used</span><span>Δ p95</span><span>decision</span>
                  </div>
                  {view.candidates.map(candidate => (
                    <div className="table-row" key={candidate.indexName}>
                      <code>{candidate.indexName}</code>
                      <span className={candidate.usedIndex ? 'yes' : 'no'}>{candidate.usedIndex ? 'YES' : 'NO'}</span>
                      <div className="delta">
                        <div><i style={{ width: `${Math.max(0, Math.min(100, candidate.improvementPercent))}%` }} /></div>
                        <span>{candidate.improvementPercent}%</span>
                      </div>
                      <span className={`decision ${candidate.status.toLowerCase()}`}>{candidate.status}</span>
                    </div>
                  ))}
                </div>
              )}

              {view.productionDdl && (
                <div className="ddl">
                  <div className="ddl-head">
                    <span>PRODUCTION DDL / NOT EXECUTED</span>
                    <button onClick={copyDdl}>{copied ? 'copied' : 'copy'}</button>
                  </div>
                  <pre>{view.productionDdl}</pre>
                  <p>rollback: {view.rollbackDdl}</p>
                </div>
              )}

              {view.status === 'AWAITING_APPROVAL' ? (
                <div className="approval">
                  <div className="rules-title">Human approval gate</div>
                  <div className="approval-row">
                    <input value={approver} onChange={event => setApprover(event.target.value)} aria-label="审批人" />
                    <input value={note} onChange={event => setNote(event.target.value)} aria-label="审批备注" />
                  </div>
                  <div className="approval-actions">
                    <button className="btn primary" onClick={() => decide('approve')}>批准 DDL</button>
                    <button className="btn danger" onClick={() => decide('reject')}>驳回</button>
                  </div>
                </div>
              ) : view.approval?.status !== 'PENDING' && (
                <p className="approval-note">
                  approval: {view.approval.status} by {view.approval.approver} — {view.approval.note}
                </p>
              )}
            </>
          )}
        </section>
      </main>

      <footer>
        <span>Spring Boot 3.5 · Spring Cloud Gateway · MySQL 8.4 shadow lab · React 18</span>
        <span>同一套 API，两个前端：Vue 3 / React 18。</span>
      </footer>
    </div>
  )
}

export default App
