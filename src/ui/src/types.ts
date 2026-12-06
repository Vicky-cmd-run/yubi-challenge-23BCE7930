export interface BookLevel {
  price: number;
  lots: number;
}

export interface TelemetryFrame {
  tick: number;
  timestampMs: number;
  scenario: string;

  truePrice: number;
  midPrice: number;
  microPrice: number;
  reservationPrice: number;
  agentBidPrice: number;
  agentBidLots: number;
  agentAskPrice: number;
  agentAskLots: number;

  inventoryLots: number;
  maxPositionLots: number;
  shieldState: 'NORMAL' | 'DEFENSIVE' | 'HALT' | 'PROBATION_REENTRY';
  shieldInterventions: number;
  haltCount: number;

  agentTotalPnl: number;
  spreadCapturePnl: number;
  inventoryDriftPnl: number;
  netFeesRebates: number;
  maxDrawdown: number;
  sharpeRatio: number;
  totalFills: number;
  totalVolumeLots: number;

  pureAsRivalPnl: number;
  pureAsInventory: number;
  naiveRivalPnl: number;
  naiveInventory: number;
  sniperPnl: number;
  spooferPnl: number;
  predatorPnl: number;

  probBenign: number;
  probToxic: number;
  probSpoof: number;
  vpin: number;
  hawkesRatio: number;
  ofi: number;
  spoofScore: number;
  ewmaMarkoutTicks: number;

  activeArmName: string;
  armProbabilities: number[];

  bids: BookLevel[];
  asks: BookLevel[];

  latencyP50Ns: number;
  latencyP99Ns: number;
  latencyP999Ns: number;
}
