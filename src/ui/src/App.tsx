import React, { useEffect, useId, useRef, useState } from 'react';
import type { TelemetryFrame } from './types';

const ARM_NAMES = ['Tight Harvest', 'Balanced GLFT', 'Inventory Unwind', 'Toxic Fortress'];
const ARM_KEYS = ['TIGHT', 'BALANCED', 'INVENTORY', 'TOXIC'];
const TRACE_LIMIT = 150;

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
  const [connected, setConnected] = useState<boolean>(false);
  const [paused, setPaused] = useState<boolean>(false);
  const [posLimit, setPosLimit] = useState<number>(80);
  const [theme, setTheme] = useState<'light' | 'dark'>('light');
  const [chartTab, setChartTab] = useState<'pnl' | 'quotes'>('pnl');
  const [log, setLog] = useState<{ ts: string; text: string }[]>([
    { ts: new Date().toLocaleTimeString(), text: 'Stream connected. Simplex Safety Shield armed.' }
  ]);

  const prevShieldRef = useRef<string>('NORMAL');
  const sliderId = useId();
  const tableCaptionId = useId();

  const appendLog = (text: string) => {
    const ts = new Date().toLocaleTimeString();
    setLog((prev) => [{ ts, text }, ...prev].slice(0, 14));
  };

  useEffect(() => {
    const es = new EventSource('/api/stream');
    es.onopen = () => setConnected(true);
    es.onerror = () => setConnected(false);
    es.onmessage = (ev) => {
      try {
        const d: TelemetryFrame = JSON.parse(ev.data);
        setFrame(d);
        if (d.shieldState !== prevShieldRef.current) {
          appendLog(`Risk Gate changed: ${prevShieldRef.current} → ${d.shieldState}`);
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
          return next.length > TRACE_LIMIT ? next.slice(next.length - TRACE_LIMIT) : next;
        });
      } catch {
        // Ignore malformed frame
      }
    };
    return () => es.close();
  }, []);

  const sendCmd = async (cmd: string, val?: number) => {
    const qs = val !== undefined ? `?cmd=${cmd}&val=${val}` : `?cmd=${cmd}`;
    await fetch(`/api/action${qs}`, { method: 'POST' });
    if (cmd === 'sniper') appendLog('Injected Informed Sniper Sweep (+16 ticks jump).');
    if (cmd === 'spoof') appendLog('Injected 340-lot Ephemeral Spoof Wall (2 ms).');
    if (cmd === 'crash') appendLog('Injected Flash Crash shock (-45 ticks).');
    if (cmd === 'pump') appendLog('Injected Upward News Jump (+45 ticks).');
    if (cmd === 'pause') { setPaused(true); appendLog('Arena paused.'); }
    if (cmd === 'resume') { setPaused(false); appendLog('Arena resumed.'); }
    if (cmd === 'reset') { setTrace([]); appendLog('Tournament session reset.'); }
    if (cmd === 'maxpos' && val !== undefined) appendLog(`Updated Max Position Ceiling to ±${val} lots.`);
  };

  const handleSlider = (e: React.ChangeEvent<HTMLInputElement>) => {
    const next = Number(e.target.value);
    setPosLimit(next);
    void sendCmd('maxpos', next);
  };

  if (!frame) {
    return (
      <div className="app-shell" data-theme={theme}>
        <header className="navbar">
          <div className="nav-brand">
            <div className="brand-mark">VG</div>
            <div>
              <div className="brand-name">Yubi MM-ADAPT</div>
              <div className="brand-meta">Connecting to JVM telemetry stream...</div>
            </div>
          </div>
        </header>
      </div>
    );
  }

  const fmtUsd = (n: number) => `${n >= 0 ? '+' : '-'}$${Math.abs(n).toFixed(2)}`;
  const tone = (n: number) => (n > 0.005 ? 'pos' : n < -0.005 ? 'neg' : '');
  const utilPct = Math.min(100, Math.round((Math.abs(frame.inventoryLots) / Math.max(1, frame.maxPositionLots)) * 100));
  const spreadTicks =
    frame.asks.length > 0 && frame.bids.length > 0
      ? ((frame.asks[0].price - frame.bids[0].price) * 100).toFixed(0)
      : '--';

  const maxDepthLots = Math.max(1, ...frame.bids.map((b) => b.lots), ...frame.asks.map((a) => a.lots));
  const asksTopDown = [...frame.asks].slice(0, 6).reverse();
  const bidsTopDown = frame.bids.slice(0, 6);

  return (
    <div className="app-shell" data-theme={theme}>
      <header className="navbar">
        <div className="nav-brand">
          <div className="brand-mark">VG</div>
          <div>
            <div className="brand-name">Yubi MM-ADAPT Execution Desk</div>
            <div className="brand-meta">
              <span className={`status-dot ${connected ? '' : 'off'}`} />
              <span>YUBI-10Y-BENCH</span>
              <span>·</span>
              <span>Tick #{frame.tick.toLocaleString()}</span>
              <span>·</span>
              <span>WS Gateway Ready</span>
            </div>
          </div>
        </div>

        <div className="nav-right">
          <span className="latency-chip" title="HotSpot C2 warmed quote latency via HdrHistogram">
            p50 {frame.latencyP50Ns} ns · p99 {(frame.latencyP99Ns / 1000).toFixed(2)} µs
          </span>
          <span className={`gate-chip gate-${frame.shieldState}`}>
            Shield: {frame.shieldState.replace('_', ' ')}
          </span>
          <button
            type="button"
            className="ui-btn ui-btn-ghost"
            onClick={() => setTheme((t) => (t === 'light' ? 'dark' : 'light'))}
          >
            {theme === 'light' ? 'Dark Mode' : 'Light Mode'}
          </button>
        </div>
      </header>

      <main className="container">
        {/* 4-Card Executive Summary */}
        <section className="kpi-strip" aria-label="Account Key Metrics">
          <div className="card kpi-card">
            <div className="kpi-title">
              <span>Net Mark-to-Market PnL</span>
              <span>Sharpe {frame.sharpeRatio.toFixed(2)}</span>
            </div>
            <div className={`kpi-main ${tone(frame.agentTotalPnl)}`}>{fmtUsd(frame.agentTotalPnl)}</div>
            <div className="kpi-foot">Max Drawdown ${frame.maxDrawdown.toFixed(2)} · {frame.totalFills} fills</div>
          </div>

          <div className="card kpi-card">
            <div className="kpi-title">
              <span>Spread Capture Edge</span>
              <span>Rebates {fmtUsd(frame.netFeesRebates)}</span>
            </div>
            <div className={`kpi-main ${tone(frame.spreadCapturePnl)}`}>{fmtUsd(frame.spreadCapturePnl)}</div>
            <div className="kpi-foot">Inventory Carry {fmtUsd(frame.inventoryDriftPnl)} · Markout {frame.ewmaMarkoutTicks.toFixed(2)}t</div>
          </div>

          <div className="card kpi-card">
            <div className="kpi-title">
              <span>Net Inventory Exposure</span>
              <span>{utilPct}% of limit</span>
            </div>
            <div className="kpi-main">
              {frame.inventoryLots > 0 ? `+${frame.inventoryLots}` : frame.inventoryLots} / ±{frame.maxPositionLots} lots
            </div>
            <div className="util-bar">
              <div className="util-fill" style={{ inlineSize: `${utilPct}%` }} />
            </div>
          </div>

          <div className="card kpi-card">
            <div className="kpi-title">
              <span>Active Quotes (Bid / Ask)</span>
              <span>Res ${frame.reservationPrice.toFixed(2)}</span>
            </div>
            <div className="kpi-main">
              {frame.agentBidLots > 0 ? frame.agentBidPrice.toFixed(2) : 'HALT'} /{' '}
              {frame.agentAskLots > 0 ? frame.agentAskPrice.toFixed(2) : 'HALT'}
            </div>
            <div className="kpi-foot">
              Clip {frame.agentBidLots} × {frame.agentAskLots} lots · Clamps {frame.shieldInterventions}
            </div>
          </div>
        </section>

        {/* Interactive Stress & Risk Controls */}
        <section className="card control-bar" aria-label="Interactive Stress Controls">
          <div className="btn-row">
            <span className="bar-label">Simulate Stress:</span>
            <button type="button" className="ui-btn ui-btn-danger" onClick={() => void sendCmd('sniper')}>
              Sniper Sweep
            </button>
            <button type="button" className="ui-btn ui-btn-warn" onClick={() => void sendCmd('spoof')}>
              Spoof Wall (340L)
            </button>
            <button type="button" className="ui-btn ui-btn-danger" onClick={() => void sendCmd('crash')}>
              Flash Crash (-45t)
            </button>
            <button type="button" className="ui-btn" onClick={() => void sendCmd('pump')}>
              News Jump (+45t)
            </button>
            <button type="button" className="ui-btn ui-btn-ghost" onClick={() => void sendCmd(paused ? 'resume' : 'pause')}>
              {paused ? 'Resume' : 'Pause'}
            </button>
            <button type="button" className="ui-btn ui-btn-ghost" onClick={() => void sendCmd('reset')}>
              Reset
            </button>
          </div>

          <div className="slider-group">
            <label htmlFor={sliderId}>Max Position Limit</label>
            <input
              id={sliderId}
              type="range"
              min={15}
              max={180}
              step={5}
              value={posLimit}
              aria-valuetext={`${posLimit} lots maximum position`}
              onChange={handleSlider}
              style={
                {
                  '--attr-min': 15,
                  '--attr-max': 180,
                  '--control-value': posLimit
                } as React.CSSProperties
              }
            />
            <output htmlFor={sliderId}>±{posLimit} L</output>
          </div>
        </section>

        {/* Main 2-Column Workspace */}
        <div className="grid-main">
          {/* Left Column: Primary Charts + Strategy Comparison Table */}
          <div className="stack">
            <section className="card">
              <div className="section-head">
                <div>
                  <h2 className="section-title">
                    {chartTab === 'pnl' ? 'Cumulative Performance vs. Baselines' : 'Live Quote Envelope vs. Fundamental'}
                  </h2>
                </div>
                <div className="segmented" role="tablist" aria-label="Chart View">
                  <button
                    type="button"
                    role="tab"
                    aria-selected={chartTab === 'pnl'}
                    className={`seg-btn ${chartTab === 'pnl' ? 'active' : ''}`}
                    onClick={() => setChartTab('pnl')}
                  >
                    PnL Comparison
                  </button>
                  <button
                    type="button"
                    role="tab"
                    aria-selected={chartTab === 'quotes'}
                    className={`seg-btn ${chartTab === 'quotes' ? 'active' : ''}`}
                    onClick={() => setChartTab('quotes')}
                  >
                    Quote Spread Band
                  </button>
                </div>
              </div>

              <div className="section-body">
                {chartTab === 'pnl' ? (
                  <>
                    <div className="chart-legend-bar">
                      <span><i className="dot-legend" style={{ background: 'var(--brand)' }} />MM-ADAPT ({fmtUsd(frame.agentTotalPnl)})</span>
                      <span><i className="dot-legend" style={{ background: 'var(--warn)' }} />Pure AS ({fmtUsd(frame.pureAsRivalPnl)})</span>
                      <span><i className="dot-legend" style={{ background: 'var(--ask)' }} />Naive MM ({fmtUsd(frame.naiveRivalPnl)})</span>
                    </div>
                    <CleanAreaChart
                      points={trace}
                      primaryColor="var(--brand)"
                      series={[
                        { color: 'var(--ask)', width: 1.4, get: (p) => p.naivePnl },
                        { color: 'var(--warn)', width: 1.5, get: (p) => p.pureAsPnl },
                        { color: 'var(--brand)', width: 2.3, area: true, get: (p) => p.ourPnl }
                      ]}
                      fmtY={(v) => `${v >= 0 ? '+' : '-'}$${Math.abs(v).toFixed(0)}`}
                      zeroLine
                    />
                  </>
                ) : (
                  <>
                    <div className="chart-legend-bar">
                      <span><i className="dot-legend" style={{ background: 'var(--bid)' }} />Our Bid (${frame.agentBidPrice.toFixed(2)})</span>
                      <span><i className="dot-legend" style={{ background: 'var(--text-muted)' }} />Latent True Price (${frame.truePrice.toFixed(2)})</span>
                      <span><i className="dot-legend" style={{ background: 'var(--ask)' }} />Our Ask (${frame.agentAskPrice.toFixed(2)})</span>
                    </div>
                    <CleanAreaChart
                      points={trace}
                      primaryColor="var(--bid)"
                      series={[
                        { color: 'var(--text-muted)', width: 1.3, dashed: true, get: (p) => p.truePx },
                        { color: 'var(--bid)', width: 1.8, get: (p) => p.bidPx },
                        { color: 'var(--ask)', width: 1.8, get: (p) => p.askPx }
                      ]}
                      fmtY={(v) => `$${v.toFixed(2)}`}
                      zeroLine={false}
                    />
                  </>
                )}
              </div>
            </section>

            <section className="card">
              <div className="section-head">
                <h2 className="section-title">6-Agent Head-to-Head Tournament Blotter</h2>
                <span className="section-sub">Shared L3 FIFO Order Book</span>
              </div>
              <div tabIndex={0} role="region" aria-labelledby={tableCaptionId} className="table-wrapper">
                <table
                  className="clean-table"
                  style={
                    {
                      '--label-2': '"Strategy"',
                      '--label-3': '"Inventory"',
                      '--label-4': '"Net PnL"'
                    } as React.CSSProperties
                  }
                >
                  <caption id={tableCaptionId}>Head-to-head market-making participant leaderboard</caption>
                  <thead>
                    <tr>
                      <th scope="col">Participant</th>
                      <th scope="col">Architecture</th>
                      <th scope="col">Net Position</th>
                      <th scope="col">Net PnL (USD)</th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr className="self-row">
                      <th scope="row">MM-ADAPT (Ours)</th>
                      <td>GLFT + 3-State HMM + EXP3 + Simplex Shield</td>
                      <td className="mono-num">{frame.inventoryLots} lots</td>
                      <td className={`mono-num ${tone(frame.agentTotalPnl)}`}>{fmtUsd(frame.agentTotalPnl)}</td>
                    </tr>
                    <tr>
                      <th scope="row">Pure Avellaneda-Stoikov</th>
                      <td>Inventory Skew Only (No Toxicity Shield)</td>
                      <td className="mono-num">{frame.pureAsInventory} lots</td>
                      <td className={`mono-num ${tone(frame.pureAsRivalPnl)}`}>{fmtUsd(frame.pureAsRivalPnl)}</td>
                    </tr>
                    <tr>
                      <th scope="row">Naive Symmetric MM</th>
                      <td>Fixed Spread + Raw Top-1 Microprice</td>
                      <td className="mono-num">{frame.naiveInventory} lots</td>
                      <td className={`mono-num ${tone(frame.naiveRivalPnl)}`}>{fmtUsd(frame.naiveRivalPnl)}</td>
                    </tr>
                    <tr>
                      <th scope="row">Informed Latency Sniper</th>
                      <td>5 ms Merton Jump Alpha Taker</td>
                      <td className="mono-num">Adversary</td>
                      <td className={`mono-num ${tone(frame.sniperPnl)}`}>{fmtUsd(frame.sniperPnl)}</td>
                    </tr>
                    <tr>
                      <th scope="row">Layered Spoofer Bot</th>
                      <td>340-Lot Phantom Flash + IOC Sweep</td>
                      <td className="mono-num">Adversary</td>
                      <td className={`mono-num ${tone(frame.spooferPnl)}`}>{fmtUsd(frame.spooferPnl)}</td>
                    </tr>
                  </tbody>
                </table>
              </div>
            </section>
          </div>

          {/* Right Column: DOM Ladder + Regime & Policy + Activity Log */}
          <div className="stack">
            <section className="card">
              <div className="section-head">
                <h2 className="section-title">Order Book Ladder (L2)</h2>
                <span className="section-sub">Spread {spreadTicks}t</span>
              </div>
              <div className="dom-list">
                <div className="dom-head">
                  <span>Our Quote</span>
                  <span style={{ textAlign: 'center' }}>Price</span>
                  <span style={{ textAlign: 'end' }}>Depth</span>
                </div>
                {asksTopDown.map((lvl, idx) => {
                  const mine = frame.agentAskLots > 0 && Math.abs(lvl.price - frame.agentAskPrice) < 0.001;
                  const pct = Math.min(100, (lvl.lots / maxDepthLots) * 100);
                  return (
                    <div key={`a-${idx}`} className="dom-row">
                      <div className="dom-depth" style={{ inlineSize: `${pct}%`, background: 'var(--ask-bg)' }} />
                      <span className="dom-mine neg">{mine ? `ASK ${frame.agentAskLots}L` : ''}</span>
                      <span className="dom-price neg">${lvl.price.toFixed(2)}</span>
                      <span className="dom-qty">{lvl.lots}</span>
                    </div>
                  );
                })}

                <div className="dom-spread-bar">
                  <span>True <strong>${frame.truePrice.toFixed(2)}</strong></span>
                  <span>Age-Micro <strong>${frame.microPrice.toFixed(2)}</strong></span>
                </div>

                {bidsTopDown.map((lvl, idx) => {
                  const mine = frame.agentBidLots > 0 && Math.abs(lvl.price - frame.agentBidPrice) < 0.001;
                  const pct = Math.min(100, (lvl.lots / maxDepthLots) * 100);
                  return (
                    <div key={`b-${idx}`} className="dom-row">
                      <div className="dom-depth" style={{ inlineSize: `${pct}%`, background: 'var(--bid-bg)' }} />
                      <span className="dom-mine pos">{mine ? `BID ${frame.agentBidLots}L` : ''}</span>
                      <span className="dom-price pos">${lvl.price.toFixed(2)}</span>
                      <span className="dom-qty">{lvl.lots}</span>
                    </div>
                  );
                })}
              </div>
            </section>

            <section className="card">
              <div className="section-head">
                <h2 className="section-title">Adversarial Intelligence & Policy</h2>
                <span className="section-sub">{frame.activeArmName}</span>
              </div>
              <div className="section-body">
                <div className="mini-grid">
                  <div className="mini-stat" title="Volume-Synchronized Probability of Informed Trading">
                    <span>VPIN Toxicity</span>
                    <strong className={frame.vpin > 0.55 ? 'neg' : ''}>{(frame.vpin * 100).toFixed(1)}%</strong>
                  </div>
                  <div className="mini-stat" title="Self-exciting trade arrival burst ratio">
                    <span>Hawkes Burst</span>
                    <strong>{frame.hawkesRatio.toFixed(2)}×</strong>
                  </div>
                  <div className="mini-stat" title="Normalized top-of-book Order Flow Imbalance">
                    <span>Order Flow (OFI)</span>
                    <strong>{frame.ofi >= 0 ? `+${frame.ofi.toFixed(2)}` : frame.ofi.toFixed(2)}</strong>
                  </div>
                  <div className="mini-stat" title="Age-weighted large-size spoof wall score">
                    <span>Spoof Signal</span>
                    <strong>{(frame.spoofScore * 100).toFixed(1)}%</strong>
                  </div>
                </div>

                <div className="subhead">Bayesian HMM Regime Beliefs</div>
                <div className="meter-stack">
                  <MeterLine label="Calm / Benign" val={frame.probBenign} color="var(--bid)" />
                  <MeterLine label="Toxic Sweep" val={frame.probToxic} color="var(--ask)" />
                  <MeterLine label="Spoof Attack" val={frame.probSpoof} color="var(--warn)" />
                </div>

                <div className="subhead">EXP3 Bandit Strategy Weights</div>
                <div className="meter-stack">
                  {ARM_NAMES.map((name, i) => {
                    const active = frame.activeArmName.startsWith(ARM_KEYS[i]);
                    return (
                      <MeterLine
                        key={name}
                        label={name}
                        val={frame.armProbabilities[i] ?? 0.25}
                        color={active ? 'var(--brand)' : 'var(--border-strong)'}
                      />
                    );
                  })}
                </div>
              </div>
            </section>

            <section className="card">
              <div className="section-head">
                <h2 className="section-title">Operator Activity Log</h2>
                <span className="section-sub">Live Events</span>
              </div>
              <div className="tape-list">
                {log.map((item, idx) => (
                  <div key={idx} className="tape-row">
                    <span className="tape-ts">{item.ts}</span>
                    <span>{item.text}</span>
                  </div>
                ))}
              </div>
            </section>
          </div>
        </div>
      </main>
    </div>
  );
}

function MeterLine({ label, val, color }: { label: string; val: number; color: string }) {
  const pct = Math.max(0, Math.min(100, val * 100));
  return (
    <div className="meter-line">
      <span>{label}</span>
      <div className="meter-rail">
        <div className="meter-bar" style={{ inlineSize: `${pct.toFixed(1)}%`, background: color }} />
      </div>
      <span>{pct.toFixed(1)}%</span>
    </div>
  );
}

interface LineSpec {
  color: string;
  width: number;
  dashed?: boolean;
  area?: boolean;
  get: (pt: TracePoint) => number;
}

function CleanAreaChart({
  points,
  series,
  primaryColor,
  fmtY,
  zeroLine
}: {
  points: TracePoint[];
  series: LineSpec[];
  primaryColor: string;
  fmtY: (v: number) => string;
  zeroLine: boolean;
}) {
  const gradId = useId();
  const W = 720;
  const H = 216;
  const padL = 58;
  const padR = 14;
  const padT = 12;
  const padB = 16;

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
  if (zeroLine) {
    lo = Math.min(lo, -5);
    hi = Math.max(hi, 5);
  }
  if (hi - lo < 0.05) {
    lo -= 0.025;
    hi += 0.025;
  }
  const margin = (hi - lo) * 0.08;
  lo -= margin;
  hi += margin;
  const span = hi - lo;

  const plotW = W - padL - padR;
  const plotH = H - padT - padB;
  const xAt = (i: number) => padL + (i / (points.length - 1)) * plotW;
  const yAt = (v: number) => padT + (1 - (v - lo) / span) * plotH;
  const ticks = [hi, lo + span * 0.66, lo + span * 0.33, lo];

  return (
    <svg className="chart-svg" viewBox={`0 0 ${W} ${H}`} role="img" aria-label="Time-series performance chart">
      <defs>
        <linearGradient id={gradId} x1="0" y1="0" x2="0" y2="1">
          <stop offset="0%" stopColor={primaryColor} stopOpacity="0.18" />
          <stop offset="100%" stopColor={primaryColor} stopOpacity="0.0" />
        </linearGradient>
      </defs>

      {ticks.map((tv, idx) => {
        const y = yAt(tv);
        return (
          <g key={idx}>
            <line x1={padL} y1={y} x2={W - padR} y2={y} stroke="var(--chart-grid)" strokeWidth="1" />
            <text
              x={padL - 8}
              y={y + 3.5}
              textAnchor="end"
              fill="var(--text-muted)"
              fontSize="10.5"
              fontFamily="ui-monospace, SFMono-Regular, Menlo, monospace"
            >
              {fmtY(tv)}
            </text>
          </g>
        );
      })}

      {zeroLine && lo < 0 && hi > 0 && (
        <line x1={padL} y1={yAt(0)} x2={W - padR} y2={yAt(0)} stroke="var(--border-strong)" strokeDasharray="4 4" />
      )}

      {series.map((s, idx) => {
        const linePath = points
          .map((pt, i) => `${i === 0 ? 'M' : 'L'}${xAt(i).toFixed(1)},${yAt(s.get(pt)).toFixed(1)}`)
          .join(' ');
        const baselineY = zeroLine && lo < 0 && hi > 0 ? yAt(0) : H - padB;
        const areaPath = `${linePath} L${xAt(points.length - 1).toFixed(1)},${baselineY.toFixed(1)} L${xAt(0).toFixed(1)},${baselineY.toFixed(1)} Z`;
        return (
          <g key={idx}>
            {s.area && <path d={areaPath} fill={`url(#${gradId})`} />}
            <path
              d={linePath}
              fill="none"
              stroke={s.color}
              strokeWidth={s.width}
              strokeDasharray={s.dashed ? '4 4' : undefined}
            />
          </g>
        );
      })}
    </svg>
  );
}
