import React, { useEffect, useId, useState } from 'react';
import type { TelemetryFrame } from './types';

const ARM_LABELS = ['TIGHT_HARVEST', 'BALANCED_GLFT', 'INV_UNWIND', 'TOXIC_FORTRESS'];
const MAX_POINTS = 150;

interface TracePoint {
  tick: number;
  ourPnl: number;
  pureAsPnl: number;
  naivePnl: number;
  truePx: number;
  bidPx: number;
  askPx: number;
}

export function App() {
  const [frame, setFrame] = useState<TelemetryFrame | null>(null);
  const [trace, setTrace] = useState<TracePoint[]>([]);
  const [live, setLive] = useState<boolean>(false);
  const [paused, setPaused] = useState<boolean>(false);
  const [posLimit, setPosLimit] = useState<number>(80);
  const [theme, setTheme] = useState<'dark' | 'light'>('dark');
  const [events, setEvents] = useState<{ ts: string; msg: string }[]>([
    { ts: new Date().toLocaleTimeString(), msg: 'Connected to zero-GC JVM telemetry stream.' }
  ]);
  const prevShieldRef = React.useRef<string>('NORMAL');

  const pushLog = (msg: string) => {
    const ts = new Date().toLocaleTimeString();
    setEvents((prev) => [{ ts, msg }, ...prev].slice(0, 12));
  };

  const sliderId = useId();
  const blotterCaptionId = useId();

  useEffect(() => {
    const es = new EventSource('/api/stream');
    es.onopen = () => setLive(true);
    es.onerror = () => setLive(false);
    es.onmessage = (ev) => {
      try {
        const d: TelemetryFrame = JSON.parse(ev.data);
        setFrame(d);
        if (d.shieldState !== prevShieldRef.current) {
          pushLog(`Risk Gate transitioned: ${prevShieldRef.current} → ${d.shieldState}`);
          prevShieldRef.current = d.shieldState;
        }
        setTrace((prev) => {
          const pt: TracePoint = {
            tick: d.tick,
            ourPnl: d.agentTotalPnl,
            pureAsPnl: d.pureAsRivalPnl,
            naivePnl: d.naiveRivalPnl,
            truePx: d.truePrice,
            bidPx: d.agentBidLots > 0 ? d.agentBidPrice : d.midPrice,
            askPx: d.agentAskLots > 0 ? d.agentAskPrice : d.midPrice
          };
          if (prev.length > 0 && d.tick < prev[prev.length - 1].tick) {
            return [pt];
          }
          const next = [...prev, pt];
          return next.length > MAX_POINTS ? next.slice(next.length - MAX_POINTS) : next;
        });
      } catch {
        // Ignore malformed SSE frame
      }
    };
    return () => es.close();
  }, []);

  const dispatchCmd = async (cmd: string, val?: number) => {
    const qs = val !== undefined ? `?cmd=${cmd}&val=${val}` : `?cmd=${cmd}`;
    await fetch(`/api/action${qs}`, { method: 'POST' });
    if (cmd === 'sniper') pushLog('Injected Informed Sniper Sweep (+16t news jump).');
    if (cmd === 'spoof') pushLog('Injected 340-lot Ephemeral Spoof Wall (2ms lifetime).');
    if (cmd === 'crash') pushLog('Injected Flash Crash shock (-45 ticks).');
    if (cmd === 'pump') pushLog('Injected Upward News Jump (+45 ticks).');
    if (cmd === 'pause') { setPaused(true); pushLog('Simulation paused.'); }
    if (cmd === 'resume') { setPaused(false); pushLog('Simulation resumed.'); }
    if (cmd === 'reset') { setTrace([]); pushLog('Session reset to tick 0.'); }
    if (cmd === 'maxpos' && val !== undefined) pushLog(`Updated live Max Position ceiling to ±${val} lots.`);
  };

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.target instanceof HTMLInputElement) return;
      if (e.key === '1') void dispatchCmd('sniper');
      if (e.key === '2') void dispatchCmd('spoof');
      if (e.key === '3') void dispatchCmd('crash');
      if (e.key === '4') void dispatchCmd('pump');
      if (e.key === ' ') {
        e.preventDefault();
        void dispatchCmd(paused ? 'resume' : 'pause');
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [paused]);

  const onLimitChange = (e: React.ChangeEvent<HTMLInputElement>) => {
    const next = Number(e.target.value);
    setPosLimit(next);
    void dispatchCmd('maxpos', next);
  };

  if (!frame) {
    return (
      <div className="desk-shell">
        <header className="status-strip">
          <div className="strip-left">
            <span className="instrument-id">YUBI-CORP-10Y</span>
            <span className="kv">Waiting for JVM telemetry stream on /api/stream...</span>
          </div>
        </header>
      </div>
    );
  }

  const fmtSigned = (n: number) => `${n >= 0 ? '+' : '-'}$${Math.abs(n).toFixed(2)}`;
  const tone = (n: number) => (n > 0.005 ? 'up' : n < -0.005 ? 'dn' : '');
  const spreadCents =
    frame.asks.length > 0 && frame.bids.length > 0
      ? ((frame.asks[0].price - frame.bids[0].price) * 100).toFixed(0)
      : '--';

  const maxDepthLots = Math.max(
    1,
    ...frame.bids.map((b) => b.lots),
    ...frame.asks.map((a) => a.lots)
  );

  // Asks rendered descending (furthest ask on top, best ask right above spread strip)
  const asksTopDown = [...frame.asks].slice(0, 6).reverse();
  const bidsTopDown = frame.bids.slice(0, 6);

  return (
    <div className="desk-shell" data-theme={theme}>
      {/* Top Institutional Status Bar */}
      <header className="status-strip">
        <div className="strip-left">
          <span>
            <span className={`feed-dot ${live ? '' : 'off'}`} />
            <span className="instrument-id">YUBI-10Y-BENCH</span>
          </span>
          <span className="kv">
            SEQ <strong>{frame.tick.toLocaleString()}</strong>
          </span>
          <span className="kv">
            SIM TIME <strong>{(frame.timestampMs / 1000).toFixed(2)}s</strong>
          </span>
          <span className="kv" title="HotSpot C2 warmed quote-decision latency measured via HdrHistogram">
            DECISION LATENCY <strong>p50 {frame.latencyP50Ns}ns</strong> / <strong>p99 {(frame.latencyP99Ns / 1000).toFixed(2)}µs</strong>
          </span>
        </div>
        <div className="strip-right">
          <span className="kv">
            POLICY ARM <strong>{frame.activeArmName}</strong>
          </span>
          <span className="kv">
            SHIELD CLAMPS <strong>{frame.shieldInterventions}</strong> (HALTS: <strong>{frame.haltCount}</strong>)
          </span>
          <span className={`state-tag state-${frame.shieldState}`}>RISK GATE: {frame.shieldState}</span>
          <button
            type="button"
            className="desk-btn"
            onClick={() => setTheme((t) => (t === 'dark' ? 'light' : 'dark'))}
            title="Switch between Dark Carbon and Light Paper desk theme"
          >
            {theme === 'dark' ? 'Light Theme' : 'Dark Theme'}
          </button>
        </div>
      </header>

      {/* Fault-Injection & Live Risk Limit Toolbar */}
      <section className="toolbar" aria-label="Desk Stress Controls">
        <div className="toolbar-group">
          <span className="toolbar-label">Fault Injection:</span>
          <button type="button" className="desk-btn desk-btn-stress" onClick={() => void dispatchCmd('sniper')}>
            <span className="kbd">[1]</span>Sniper Sweep (+16t)
          </button>
          <button type="button" className="desk-btn desk-btn-spoof" onClick={() => void dispatchCmd('spoof')}>
            <span className="kbd">[2]</span>Spoof Bid/Ask (340L)
          </button>
          <button type="button" className="desk-btn desk-btn-stress" onClick={() => void dispatchCmd('crash')}>
            <span className="kbd">[3]</span>Jump Down (-45t)
          </button>
          <button type="button" className="desk-btn" onClick={() => void dispatchCmd('pump')}>
            <span className="kbd">[4]</span>Jump Up (+45t)
          </button>
          <button type="button" className="desk-btn" onClick={() => void dispatchCmd(paused ? 'resume' : 'pause')}>
            <span className="kbd">[Space]</span>{paused ? 'Resume' : 'Pause'}
          </button>
          <button type="button" className="desk-btn" onClick={() => void dispatchCmd('reset')}>
            Reset Session
          </button>
        </div>

        <div className="risk-control">
          <label htmlFor={sliderId}>POS CEILING (±Qmax)</label>
          <input
            id={sliderId}
            type="range"
            min={15}
            max={180}
            step={5}
            value={posLimit}
            aria-valuetext={`${posLimit} lots position ceiling`}
            onChange={onLimitChange}
            style={
              {
                '--attr-min': 15,
                '--attr-max': 180,
                '--control-value': posLimit
              } as React.CSSProperties
            }
          />
          <output htmlFor={sliderId}>±{posLimit}L</output>
        </div>
      </section>

      {/* 6-Cell Accounting Summary Strip */}
      <section className="summary-strip" aria-label="Account Ledger Summary">
        <div className="metric-cell">
          <div className="metric-label">Net Mark-to-Market PnL</div>
          <div className={`metric-val ${tone(frame.agentTotalPnl)}`}>{fmtSigned(frame.agentTotalPnl)}</div>
          <div className="metric-note">Sharpe {frame.sharpeRatio.toFixed(2)}</div>
        </div>
        <div className="metric-cell">
          <div className="metric-label">Spread Capture</div>
          <div className={`metric-val ${tone(frame.spreadCapturePnl)}`}>{fmtSigned(frame.spreadCapturePnl)}</div>
          <div className="metric-note">Rebates {fmtSigned(frame.netFeesRebates)}</div>
        </div>
        <div className="metric-cell">
          <div className="metric-label">Inventory Carry PnL</div>
          <div className={`metric-val ${tone(frame.inventoryDriftPnl)}`}>{fmtSigned(frame.inventoryDriftPnl)}</div>
          <div className="metric-note">Max DD ${frame.maxDrawdown.toFixed(2)}</div>
        </div>
        <div className="metric-cell">
          <div className="metric-label">Net Inventory</div>
          <div className="metric-val">
            {frame.inventoryLots > 0 ? `+${frame.inventoryLots}` : frame.inventoryLots}L
          </div>
          <div className="metric-note">
            Util {Math.min(100, Math.round((Math.abs(frame.inventoryLots) / Math.max(1, frame.maxPositionLots)) * 100))}% of ±{frame.maxPositionLots}L
          </div>
        </div>
        <div className="metric-cell">
          <div className="metric-label">Working Quotes</div>
          <div className="metric-val">
            {frame.agentBidLots > 0 ? frame.agentBidPrice.toFixed(2) : '---'} /{' '}
            {frame.agentAskLots > 0 ? frame.agentAskPrice.toFixed(2) : '---'}
          </div>
          <div className="metric-note">
            {frame.agentBidLots}L × {frame.agentAskLots}L (Res {frame.reservationPrice.toFixed(2)})
          </div>
        </div>
        <div className="metric-cell">
          <div className="metric-label">Executed Volume</div>
          <div className="metric-val">{frame.totalVolumeLots.toLocaleString()}L</div>
          <div className="metric-note">{frame.totalFills.toLocaleString()} fills | Markout {frame.ewmaMarkoutTicks.toFixed(2)}t</div>
        </div>
      </section>

      {/* Main 3-Column Institutional Desk Layout */}
      <main className="workspace">
        {/* Left Pane: Vertical L2 Order Book Price Ladder (DOM) */}
        <section className="pane">
          <div className="pane-head">
            <span>L2 Order Book (DOM)</span>
            <span>Sprd: {spreadCents}t</span>
          </div>
          <div className="dom-ladder">
            <div className="dom-header">
              <span>Our Quote</span>
              <span style={{ textAlign: 'center' }}>Price</span>
              <span style={{ textAlign: 'end' }}>Book Lots</span>
            </div>

            {asksTopDown.map((lvl, idx) => {
              const isOurs = frame.agentAskLots > 0 && Math.abs(lvl.price - frame.agentAskPrice) < 0.001;
              const widthPct = Math.min(100, (lvl.lots / maxDepthLots) * 100);
              return (
                <div key={`a-${idx}`} className="dom-row">
                  <div className="dom-depth-bar" style={{ inlineSize: `${widthPct}%`, background: 'var(--ask-bg)' }} />
                  <span className="dom-tag dn">{isOurs ? `ASK ${frame.agentAskLots}L` : ''}</span>
                  <span className="dom-px dn">{lvl.price.toFixed(2)}</span>
                  <span className="dom-sz">{lvl.lots}</span>
                </div>
              );
            })}

            <div className="dom-mid-strip">
              <span>True <strong>{frame.truePrice.toFixed(2)}</strong></span>
              <span>Age-Micro <strong>{frame.microPrice.toFixed(2)}</strong></span>
            </div>

            {bidsTopDown.map((lvl, idx) => {
              const isOurs = frame.agentBidLots > 0 && Math.abs(lvl.price - frame.agentBidPrice) < 0.001;
              const widthPct = Math.min(100, (lvl.lots / maxDepthLots) * 100);
              return (
                <div key={`b-${idx}`} className="dom-row">
                  <div className="dom-depth-bar" style={{ inlineSize: `${widthPct}%`, background: 'var(--bid-bg)' }} />
                  <span className="dom-tag up">{isOurs ? `BID ${frame.agentBidLots}L` : ''}</span>
                  <span className="dom-px up">{lvl.price.toFixed(2)}</span>
                  <span className="dom-sz">{lvl.lots}</span>
                </div>
              );
            })}
          </div>
        </section>

        {/* Center Pane: Charts + Strategy Blotter Table */}
        <section className="pane">
          <div className="pane-head">
            <span>Execution Telemetry & Desk Blotter</span>
            <span>Window: {trace.length} frames</span>
          </div>
          <div className="pane-body">
            {/* Chart 1: Cumulative PnL vs Baselines */}
            <div className="chart-wrap">
              <div className="chart-legend">
                <span>CUMULATIVE MTM PnL (USD)</span>
                <div className="legend-items">
                  <span><i className="swatch" style={{ background: '#5c8df6' }} />MM-ADAPT ({fmtSigned(frame.agentTotalPnl)})</span>
                  <span><i className="swatch" style={{ background: '#d4962a' }} />MM-AS-BASE ({fmtSigned(frame.pureAsRivalPnl)})</span>
                  <span><i className="swatch" style={{ background: '#e04f5f' }} />MM-NAIVE ({fmtSigned(frame.naiveRivalPnl)})</span>
                </div>
              </div>
              <AxisLineChart
                points={trace}
                series={[
                  { color: '#e04f5f', width: 1.25, get: (p) => p.naivePnl },
                  { color: '#d4962a', width: 1.35, get: (p) => p.pureAsPnl },
                  { color: '#5c8df6', width: 2.0, get: (p) => p.ourPnl }
                ]}
                formatTick={(v) => `${v >= 0 ? '+' : '-'}$${Math.abs(v).toFixed(0)}`}
                showZeroLine
              />
            </div>

            {/* Chart 2: Live Quote Envelope vs Fundamental */}
            <div className="chart-wrap">
              <div className="chart-legend">
                <span>QUOTE ENVELOPE vs LATENT FUNDAMENTAL ($)</span>
                <div className="legend-items">
                  <span><i className="swatch" style={{ background: '#2ebd85' }} />Our Bid</span>
                  <span><i className="swatch" style={{ background: '#848d9f' }} />Latent True Px</span>
                  <span><i className="swatch" style={{ background: '#e04f5f' }} />Our Ask</span>
                </div>
              </div>
              <AxisLineChart
                points={trace}
                series={[
                  { color: '#848d9f', width: 1.1, dashed: true, get: (p) => p.truePx },
                  { color: '#2ebd85', width: 1.5, get: (p) => p.bidPx },
                  { color: '#e04f5f', width: 1.5, get: (p) => p.askPx }
                ]}
                formatTick={(v) => v.toFixed(2)}
                showZeroLine={false}
              />
            </div>

            {/* Participant Blotter */}
            <div tabIndex={0} role="region" aria-labelledby={blotterCaptionId} className="table-wrapper">
              <table
                className="blotter"
                style={
                  {
                    '--label-2': '"Model"',
                    '--label-3': '"Position"',
                    '--label-4': '"MTM PnL"'
                  } as React.CSSProperties
                }
              >
                <caption id={blotterCaptionId}>Multi-agent arena participant blotter</caption>
                <thead>
                  <tr>
                    <th scope="col">Desk / Participant</th>
                    <th scope="col">Quoting / Execution Logic</th>
                    <th scope="col">Net Pos</th>
                    <th scope="col">MTM PnL (USD)</th>
                  </tr>
                </thead>
                <tbody>
                  <tr className="row-self">
                    <th scope="row">MM-ADAPT (Ours)</th>
                    <td>GLFT + 3-State HMM + EXP3 + Simplex Gate</td>
                    <td className="num">{frame.inventoryLots}L</td>
                    <td className={`num ${tone(frame.agentTotalPnl)}`}>{fmtSigned(frame.agentTotalPnl)}</td>
                  </tr>
                  <tr>
                    <th scope="row">MM-AS-BASE</th>
                    <td>Avellaneda-Stoikov (Inventory Skew Only)</td>
                    <td className="num">{frame.pureAsInventory}L</td>
                    <td className={`num ${tone(frame.pureAsRivalPnl)}`}>{fmtSigned(frame.pureAsRivalPnl)}</td>
                  </tr>
                  <tr>
                    <th scope="row">MM-SYM-NAIVE</th>
                    <td>Fixed 3t Spread + Raw Top-1 Microprice</td>
                    <td className="num">{frame.naiveInventory}L</td>
                    <td className={`num ${tone(frame.naiveRivalPnl)}`}>{fmtSigned(frame.naiveRivalPnl)}</td>
                  </tr>
                  <tr>
                    <th scope="row">TKR-SNIPER</th>
                    <td>5ms Merton Jump Latency Arbitrageur</td>
                    <td className="num">Directional</td>
                    <td className={`num ${tone(frame.sniperPnl)}`}>{fmtSigned(frame.sniperPnl)}</td>
                  </tr>
                  <tr>
                    <th scope="row">TKR-SPOOFER</th>
                    <td>340L Ephemeral Layering + IOC Sweep</td>
                    <td className="num">Opportunistic</td>
                    <td className={`num ${tone(frame.spooferPnl)}`}>{fmtSigned(frame.spooferPnl)}</td>
                  </tr>
                </tbody>
              </table>
            </div>
          </div>
        </section>

        {/* Right Pane: Microstructure Signals, HMM State & EXP3 Weights */}
        <section className="pane col-right">
          <div className="pane-head">
            <span>State Estimators & Policy</span>
            <span>p99.9: {(frame.latencyP999Ns / 1000).toFixed(2)}µs</span>
          </div>
          <div className="pane-body">
            <div className="kv-grid">
              <div className="kv-box" title="Volume-Synchronized Probability of Informed Trading across 16 fixed-volume buckets">
                <span>VPIN (Toxicity)</span>
                <span className={frame.vpin > 0.55 ? 'dn' : ''}>{(frame.vpin * 100).toFixed(1)}%</span>
              </div>
              <div className="kv-box" title="Self-exciting trade arrival intensity relative to calm baseline">
                <span>Hawkes (Burst)</span>
                <span className={frame.hawkesRatio > 2.2 ? 'warn' : ''}>{frame.hawkesRatio.toFixed(2)}×</span>
              </div>
              <div className="kv-box" title="Cont-Kukanov-Stoikov normalized top-of-book Order Flow Imbalance">
                <span>Order Flow (OFI)</span>
                <span>{frame.ofi >= 0 ? `+${frame.ofi.toFixed(2)}` : frame.ofi.toFixed(2)}</span>
              </div>
              <div className="kv-box" title="Age-weighted large-size flash imbalance detector">
                <span>Spoof Score</span>
                <span className={frame.spoofScore > 0.35 ? 'warn' : ''}>{(frame.spoofScore * 100).toFixed(1)}%</span>
              </div>
            </div>

            <div className="stat-group">
              <div className="stat-group-title">
                <span>HMM Regime Posterior</span>
                <span>Bayes Filter</span>
              </div>
              <StatBar label="Calm / Benign" value={frame.probBenign} color="var(--bid)" />
              <StatBar label="Toxic Sweep" value={frame.probToxic} color="var(--ask)" />
              <StatBar label="Spoof Attack" value={frame.probSpoof} color="var(--warn)" />
            </div>

            <div className="stat-group">
              <div className="stat-group-title">
                <span>EXP3 Bandit Allocation</span>
                <span>Online γ=0.985</span>
              </div>
              {ARM_LABELS.map((lbl, idx) => {
                const p = frame.armProbabilities[idx] ?? 0.25;
                const active = frame.activeArmName.startsWith(lbl.slice(0, 5));
                return (
                  <StatBar
                    key={lbl}
                    label={active ? `▸ ${lbl}` : `  ${lbl}`}
                    value={p}
                    color={active ? 'var(--steel)' : '#525b6e'}
                  />
                );
              })}
            </div>

            <div className="event-log">
              <div className="stat-group-title">
                <span>Operator Desk Log</span>
                <span>Live Tape</span>
              </div>
              <div className="event-log-list">
                {events.map((ev, i) => (
                  <div key={i} className="event-log-item">
                    <span className="event-time">{ev.ts}</span>
                    <span>{ev.msg}</span>
                  </div>
                ))}
              </div>
            </div>
          </div>
        </section>
      </main>
    </div>
  );
}

function StatBar({ label, value, color }: { label: string; value: number; color: string }) {
  const pct = Math.max(0, Math.min(100, value * 100));
  return (
    <div className="stat-row">
      <span style={{ whiteSpace: 'pre' }}>{label}</span>
      <div className="bar-bg">
        <div className="bar-fg" style={{ inlineSize: `${pct.toFixed(1)}%`, background: color }} />
      </div>
      <span style={{ textAlign: 'end' }}>{pct.toFixed(1)}%</span>
    </div>
  );
}

interface SeriesSpec {
  color: string;
  width: number;
  dashed?: boolean;
  get: (pt: TracePoint) => number;
}

function AxisLineChart({
  points,
  series,
  formatTick,
  showZeroLine
}: {
  points: TracePoint[];
  series: SeriesSpec[];
  formatTick: (v: number) => string;
  showZeroLine: boolean;
}) {
  const W = 680;
  const H = 156;
  const padL = 52;
  const padR = 10;
  const padT = 8;
  const padB = 14;

  if (points.length < 2) {
    return <svg className="chart-svg" viewBox={`0 0 ${W} ${H}`} />;
  }

  let lo = Infinity;
  let hi = -Infinity;
  for (const pt of points) {
    for (const s of series) {
      const v = s.get(pt);
      if (v < lo) lo = v;
      if (v > hi) hi = v;
    }
  }
  if (showZeroLine) {
    lo = Math.min(lo, -5);
    hi = Math.max(hi, 5);
  }
  if (hi - lo < 0.04) {
    lo -= 0.02;
    hi += 0.02;
  }
  const padRange = (hi - lo) * 0.08;
  lo -= padRange;
  hi += padRange;
  const span = hi - lo;

  const plotW = W - padL - padR;
  const plotH = H - padT - padB;
  const xAt = (i: number) => padL + (i / (points.length - 1)) * plotW;
  const yAt = (v: number) => padT + (1 - (v - lo) / span) * plotH;

  const yTicks = [hi, lo + span * 0.5, lo];

  return (
    <svg className="chart-svg" viewBox={`0 0 ${W} ${H}`} role="img" aria-label="Telemetry time-series chart">
      {yTicks.map((tv, idx) => {
        const y = yAt(tv);
        return (
          <g key={idx}>
            <line x1={padL} y1={y} x2={W - padR} y2={y} stroke="#1f242e" strokeWidth="1" />
            <text
              x={padL - 6}
              y={y + 3.5}
              textAnchor="end"
              fill="#687082"
              fontSize="10"
              fontFamily="ui-monospace, SFMono-Regular, Menlo, monospace"
            >
              {formatTick(tv)}
            </text>
          </g>
        );
      })}

      {showZeroLine && lo < 0 && hi > 0 && (
        <line x1={padL} y1={yAt(0)} x2={W - padR} y2={yAt(0)} stroke="#363d4d" strokeDasharray="3 3" />
      )}

      {series.map((s, idx) => {
        const d = points
          .map((pt, i) => `${i === 0 ? 'M' : 'L'}${xAt(i).toFixed(1)},${yAt(s.get(pt)).toFixed(1)}`)
          .join(' ');
        return (
          <path
            key={idx}
            d={d}
            fill="none"
            stroke={s.color}
            strokeWidth={s.width}
            strokeDasharray={s.dashed ? '3 3' : undefined}
          />
        );
      })}
    </svg>
  );
}
