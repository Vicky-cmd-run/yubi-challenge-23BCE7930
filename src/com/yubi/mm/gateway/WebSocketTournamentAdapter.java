package com.yubi.mm.gateway;

import com.yubi.mm.agent.MarketMakerAgent;
import com.yubi.mm.core.Side;
import com.yubi.mm.lob.ExecutionListener;
import com.yubi.mm.lob.LimitOrderBook;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Production Live-Tournament WebSocket Adapter (JDK 21 java.net.http.WebSocket — Zero External Dependencies).
 *
 * Bridges any live tournament WebSocket exchange feed directly into our unmodified MarketMakerAgent:
 * 1. Synchronizes incoming L3/L2 venue events into a local shadow LimitOrderBook.
 * 2. Runs MarketMakerAgent.onMarketTick() through Bayesian HMM + GLFT + EXP3 + SimplexSafetyShield.
 * 3. Emits resulting Post-Only quotes and cancels back to the live exchange over WebSocket.
 * 4. Registers a JVM shutdown hook that sends CANCEL_ALL so no orphan resting orders remain on disconnect.
 */
public final class WebSocketTournamentAdapter implements VenueGateway, ExecutionListener {

    private final MarketMakerAgent agent;
    private final LimitOrderBook shadowBook;
    private final AtomicBoolean connected = new AtomicBoolean(false);
    private final StringBuilder inboundFrameBuffer = new StringBuilder(1024);

    private WebSocket webSocket;
    private OutboundSink outboundSink;

    @FunctionalInterface
    public interface OutboundSink {
        void sendText(String payload);
    }

    public WebSocketTournamentAdapter(MarketMakerAgent agent, LimitOrderBook shadowBook) {
        this.agent = agent;
        this.shadowBook = shadowBook;
        this.outboundSink = payload -> {
            if (webSocket != null && connected.get()) {
                webSocket.sendText(payload, true);
            }
        };
    }

    /**
     * Allows deterministic in-process testing of wire protocol routing without opening real sockets.
     */
    public void setOutboundSinkForTest(OutboundSink sink) {
        this.outboundSink = sink;
        this.connected.set(true);
    }

    @Override
    public void connect(String endpointUrl, String apiKey) throws Exception {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();

        WebSocket.Builder builder = client.newWebSocketBuilder();
        if (apiKey != null && !apiKey.isBlank()) {
            builder.header("Authorization", "Bearer " + apiKey);
        }

        this.webSocket = builder.buildAsync(URI.create(endpointUrl), new WebSocket.Listener() {
            @Override
            public void onOpen(WebSocket ws) {
                connected.set(true);
                ws.request(1);
            }

            @Override
            public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
                inboundFrameBuffer.append(data);
                if (last) {
                    String msg = inboundFrameBuffer.toString();
                    inboundFrameBuffer.setLength(0);
                    handleInboundWireMessage(msg);
                }
                ws.request(1);
                return null;
            }

            @Override
            public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
                connected.set(false);
                return null;
            }

            @Override
            public void onError(WebSocket ws, Throwable error) {
                connected.set(false);
            }
        }).join();

        Runtime.getRuntime().addShutdownHook(new Thread(this::disconnect, "mm-live-cancel-all"));
    }

    /**
     * Processes an inbound exchange JSON event, updates local shadow book, and triggers agent quoting.
     */
    public void handleInboundWireMessage(String json) {
        String type = JsonWireProtocol.extractString(json, "type", "");
        long tsNs = JsonWireProtocol.extractLong(json, "tsNs", System.nanoTime());

        switch (type) {
            case "ADD" -> {
                long orderId = JsonWireProtocol.extractLong(json, "orderId", 0L);
                int pId = (int) JsonWireProtocol.extractLong(json, "participantId", 0L);
                Side side = JsonWireProtocol.extractSide(json, "side");
                long px = JsonWireProtocol.extractLong(json, "priceTicks", 0L);
                long qty = JsonWireProtocol.extractLong(json, "qtyLots", 0L);
                if (orderId > 0 && px > 0 && qty > 0) {
                    shadowBook.submitLimitOrder(orderId, pId, side, px, qty, false, tsNs, this);
                }
            }
            case "CANCEL" -> {
                long orderId = JsonWireProtocol.extractLong(json, "orderId", 0L);
                if (orderId > 0) {
                    shadowBook.cancelOrder(orderId, tsNs, this);
                }
            }
            case "TRADE" -> {
                long makerOrderId = JsonWireProtocol.extractLong(json, "makerOrderId", 0L);
                int makerId = (int) JsonWireProtocol.extractLong(json, "makerId", 0L);
                long takerOrderId = JsonWireProtocol.extractLong(json, "takerOrderId", 0L);
                int takerId = (int) JsonWireProtocol.extractLong(json, "takerId", 0L);
                Side takerSide = JsonWireProtocol.extractSide(json, "side");
                long px = JsonWireProtocol.extractLong(json, "priceTicks", 0L);
                long qty = JsonWireProtocol.extractLong(json, "qtyLots", 0L);
                // Synchronize shadow book resting liquidity BEFORE computing post-trade mid & notifying agent
                shadowBook.reduceRestingOrderOnExternalFill(makerOrderId, qty);
                long midX2 = shadowBook.hasBothSides() ? shadowBook.midTicksX2() : (px * 2L);
                agent.onExchangeTrade(makerOrderId, makerId, takerOrderId, takerId, takerSide, px, qty, midX2, tsNs);
            }
            case "TICK" -> agent.onMarketTick(shadowBook, tsNs, this);
            default -> {
                // Ignore heartbeats or unrecognized administrative frames
            }
        }
    }

    @Override
    public void sendLimitOrder(long clientOrderId, Side side, long priceTicks, long qtyLots, boolean postOnly) {
        if (outboundSink != null && connected.get()) {
            outboundSink.sendText(JsonWireProtocol.encodeNewOrder(
                    clientOrderId, agent.participantId(), side, priceTicks, qtyLots, postOnly));
        }
    }

    @Override
    public void sendCancelOrder(long clientOrderId) {
        if (outboundSink != null && connected.get()) {
            outboundSink.sendText(JsonWireProtocol.encodeCancel(clientOrderId, agent.participantId()));
        }
    }

    @Override
    public void sendCancelAll() {
        if (outboundSink != null && connected.get()) {
            outboundSink.sendText(JsonWireProtocol.encodeCancelAll(agent.participantId()));
        }
    }

    @Override
    public void disconnect() {
        if (connected.compareAndSet(true, false)) {
            if (outboundSink != null) {
                outboundSink.sendText(JsonWireProtocol.encodeCancelAll(agent.participantId()));
            }
            if (webSocket != null) {
                webSocket.sendClose(WebSocket.NORMAL_CLOSURE, "Agent shutdown");
            }
        }
    }

    @Override
    public boolean isConnected() {
        return connected.get();
    }

    // --- ExecutionListener bridge: mirrors local quote decisions out to the live tournament wire ---

    @Override
    public void onOrderAccepted(long orderId, int participantId, Side side, long priceTicks, long qtyLots, long timestampNs) {
        agent.onExchangeOrderAccepted(orderId, participantId, side, priceTicks, qtyLots);
        if (participantId == agent.participantId()) {
            sendLimitOrder(orderId, side, priceTicks, qtyLots, true);
        }
    }

    @Override
    public void onOrderCanceled(long orderId, int participantId, Side side, long priceTicks, long canceledLots, boolean stpTriggered, long timestampNs) {
        agent.onExchangeOrderCanceled(orderId, participantId, side, canceledLots);
        if (participantId == agent.participantId()) {
            sendCancelOrder(orderId);
        }
    }

    @Override
    public void onOrderRejected(long orderId, int participantId, Side side, long priceTicks, long qtyLots, RejectReason reason, long timestampNs) {}

    @Override
    public void onTrade(long makerOrderId, int makerParticipantId, long takerOrderId, int takerParticipantId, Side takerSide, long priceTicks, long executedLots, long timestampNs) {
        long midX2 = shadowBook.hasBothSides() ? shadowBook.midTicksX2() : (priceTicks * 2L);
        agent.onExchangeTrade(makerOrderId, makerParticipantId, takerOrderId, takerParticipantId, takerSide, priceTicks, executedLots, midX2, timestampNs);
    }
}
