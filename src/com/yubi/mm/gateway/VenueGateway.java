package com.yubi.mm.gateway;

import com.yubi.mm.core.Side;

/**
 * Hexagonal Port for Live Tournament & Electronic Venue Execution.
 * Decouples MarketMakerAgent from transport details (WebSocket, TCP/FIX, or local simulator).
 */
public interface VenueGateway {

    void connect(String endpointUrl, String apiKey) throws Exception;

    void sendLimitOrder(long clientOrderId, Side side, long priceTicks, long qtyLots, boolean postOnly);

    void sendCancelOrder(long clientOrderId);

    void sendCancelAll();

    void disconnect();

    boolean isConnected();
}
