package com.yubi.mm.gateway;

import com.yubi.mm.core.Side;

/**
 * Zero-Dependency, Low-Allocation JSON Wire Codec for Live Tournament Exchanges.
 *
 * Supports standard electronic venue JSON messages:
 * Inbound:
 *   {"type":"ADD","orderId":101,"participantId":5,"side":"BUY","priceTicks":9998,"qtyLots":20,"tsNs":1000}
 *   {"type":"CANCEL","orderId":101,"tsNs":1200}
 *   {"type":"TRADE","makerOrderId":101,"makerId":1,"takerOrderId":202,"takerId":9,"side":"SELL","priceTicks":9998,"qtyLots":10,"tsNs":1500}
 *   {"type":"TICK","tsNs":2000}
 *
 * Outbound:
 *   {"action":"NEW_ORDER","clientOrderId":1,"participantId":1,"side":"BUY","priceTicks":9999,"qtyLots":16,"postOnly":true}
 *   {"action":"CANCEL","clientOrderId":1,"participantId":1}
 *   {"action":"CANCEL_ALL","participantId":1}
 */
public final class JsonWireProtocol {

    private JsonWireProtocol() {}

    public static String encodeNewOrder(
            long clientOrderId,
            int participantId,
            Side side,
            long priceTicks,
            long qtyLots,
            boolean postOnly) {
        return "{\"action\":\"NEW_ORDER\",\"clientOrderId\":" + clientOrderId
                + ",\"participantId\":" + participantId
                + ",\"side\":\"" + side.name()
                + "\",\"priceTicks\":" + priceTicks
                + ",\"qtyLots\":" + qtyLots
                + ",\"postOnly\":" + postOnly + "}";
    }

    public static String encodeCancel(long clientOrderId, int participantId) {
        return "{\"action\":\"CANCEL\",\"clientOrderId\":" + clientOrderId
                + ",\"participantId\":" + participantId + "}";
    }

    public static String encodeCancelAll(int participantId) {
        return "{\"action\":\"CANCEL_ALL\",\"participantId\":" + participantId + "}";
    }

    public static String extractString(String json, String key, String defaultVal) {
        String token = "\"" + key + "\":\"";
        int start = json.indexOf(token);
        if (start < 0) {
            return defaultVal;
        }
        start += token.length();
        int end = json.indexOf('"', start);
        return end > start ? json.substring(start, end) : defaultVal;
    }

    public static long extractLong(String json, String key, long defaultVal) {
        String token = "\"" + key + "\":";
        int start = json.indexOf(token);
        if (start < 0) {
            return defaultVal;
        }
        start += token.length();
        while (start < json.length() && (json.charAt(start) == ' ' || json.charAt(start) == '"')) {
            start++;
        }
        int end = start;
        if (end < json.length() && json.charAt(end) == '-') {
            end++;
        }
        while (end < json.length() && Character.isDigit(json.charAt(end))) {
            end++;
        }
        if (end == start) {
            return defaultVal;
        }
        try {
            return Long.parseLong(json.substring(start, end));
        } catch (NumberFormatException e) {
            return defaultVal;
        }
    }

    public static Side extractSide(String json, String key) {
        String val = extractString(json, key, "BUY");
        return "SELL".equalsIgnoreCase(val) || "ASK".equalsIgnoreCase(val) ? Side.SELL : Side.BUY;
    }
}
