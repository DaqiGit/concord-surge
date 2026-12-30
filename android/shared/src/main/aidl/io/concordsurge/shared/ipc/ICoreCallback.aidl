package io.concordsurge.shared.ipc;

oneway interface ICoreCallback {
    void onStatusChanged(String statusJson);
    void onTrafficUpdated(String trafficJson);
    void onObservabilityChanged(
        int activeConnections,
        int recentRequests,
        int recentDns,
        long requestsRevision,
        long dnsRevision,
        long statsRevision
    );
    void onDelayResult(String runId, String proxyName, int delayMs, boolean done);
}
