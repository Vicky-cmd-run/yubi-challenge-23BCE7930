package com.yubi.mm.server;

import static org.junit.jupiter.api.Assertions.*;

import com.yubi.mm.sim.TelemetrySnapshot;
import com.yubi.mm.sim.TournamentSimulator;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class WarRoomHttpServerTest {

    @Test
    void verifiesTelemetrySnapshotSerializationControlRoutingAndBundledReactUi() throws Exception {
        TournamentSimulator sim = new TournamentSimulator(1234L);
        sim.stepTick();

        TelemetrySnapshot snap = new TelemetrySnapshot();
        sim.populateSnapshot(snap);
        String json = snap.toJson();
        assertTrue(json.contains("\"shieldState\":\"NORMAL\""));
        assertTrue(json.contains("\"probBenign\":"));
        assertTrue(json.contains("\"armProbabilities\":["));

        WarRoomHttpServer server = new WarRoomHttpServer(8080, sim);
        server.executeCommand("maxpos", "45");
        assertEquals(45L, sim.ourAgent().shield().maxPositionLots());

        server.executeCommand("sniper", "");
        sim.stepTick();
        assertTrue(sim.ourAgent().shield().maxPositionLots() == 45L);

        byte[] indexHtml = server.loadWebAsset("/index.html");
        assertNotNull(indexHtml, "Compiled React War-Room index.html must be present in classpath/resources");
        String html = new String(indexHtml, StandardCharsets.UTF_8);
        assertTrue(html.contains("<div id=\"root\"></div>"));
    }
}
