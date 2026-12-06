package com.yubi.mm.gateway;

import static org.junit.jupiter.api.Assertions.*;

import com.yubi.mm.agent.MarketMakerAgent;
import com.yubi.mm.core.FixedPoint;
import com.yubi.mm.lob.LimitOrderBook;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class TournamentAdapterTest {

    @Test
    void bridgesInboundVenueFeedToMarketMakerAndEmitsCancelAllOnShutdown() {
        LimitOrderBook shadowBook = new LimitOrderBook(5_000L, 15_000L, 1024);
        MarketMakerAgent agent = new MarketMakerAgent(
                1, 10_000L, 16L, 80L, FixedPoint.ticksToSubTicks(3_000L), 35_000_000L, -1L, 42L);
        WebSocketTournamentAdapter adapter = new WebSocketTournamentAdapter(agent, shadowBook);

        List<String> outboundFrames = new ArrayList<>();
        adapter.setOutboundSinkForTest(outboundFrames::add);

        // Simulate live venue L3 book arrivals + tick pulse
        adapter.handleInboundWireMessage(
                "{\"type\":\"ADD\",\"orderId\":501,\"participantId\":9,\"side\":\"BUY\",\"priceTicks\":9995,\"qtyLots\":50,\"tsNs\":1000000}");
        adapter.handleInboundWireMessage(
                "{\"type\":\"ADD\",\"orderId\":502,\"participantId\":9,\"side\":\"SELL\",\"priceTicks\":10005,\"qtyLots\":50,\"tsNs\":1000000}");
        adapter.handleInboundWireMessage("{\"type\":\"TICK\",\"tsNs\":40000000}");

        // Agent must emit Post-Only NEW_ORDER frames for both Bid and Ask
        assertTrue(outboundFrames.stream().anyMatch(f -> f.contains("\"action\":\"NEW_ORDER\"") && f.contains("\"side\":\"BUY\"") && f.contains("\"postOnly\":true")));
        assertTrue(outboundFrames.stream().anyMatch(f -> f.contains("\"action\":\"NEW_ORDER\"") && f.contains("\"side\":\"SELL\"") && f.contains("\"postOnly\":true")));

        // Inbound TRADE against resting order #501 (partial fill 30 of 50 lots, then remaining 20 lots)
        adapter.handleInboundWireMessage(
                "{\"type\":\"TRADE\",\"makerOrderId\":501,\"makerId\":9,\"takerOrderId\":900,\"takerId\":8,\"side\":\"SELL\",\"priceTicks\":9995,\"qtyLots\":30,\"tsNs\":41000000}");
        assertTrue(shadowBook.verifyBookInvariants(), "Shadow book invariants must hold after partial external TRADE");

        adapter.handleInboundWireMessage(
                "{\"type\":\"TRADE\",\"makerOrderId\":501,\"makerId\":9,\"takerOrderId\":901,\"takerId\":8,\"side\":\"SELL\",\"priceTicks\":9995,\"qtyLots\":20,\"tsNs\":42000000}");
        assertTrue(shadowBook.verifyBookInvariants(), "Shadow book invariants must hold after full external TRADE");

        // Verify graceful disconnect emits CANCEL_ALL safety frame
        adapter.disconnect();
        assertFalse(adapter.isConnected());
        assertTrue(outboundFrames.get(outboundFrames.size() - 1).contains("\"action\":\"CANCEL_ALL\""));
    }
}
