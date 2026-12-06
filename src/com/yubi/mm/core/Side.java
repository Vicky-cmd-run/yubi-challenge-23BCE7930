package com.yubi.mm.core;

/**
 * Order side with primitive sign (+1 for BUY, -1 for SELL) for branchless PnL & inventory math.
 */
public enum Side {
    BUY(1),
    SELL(-1);

    private final int sign;

    Side(int sign) {
        this.sign = sign;
    }

    public int sign() {
        return sign;
    }

    public Side opposite() {
        return this == BUY ? SELL : BUY;
    }
}
