package io.concordsurge.shared.ipc;

import android.os.ParcelFileDescriptor;
import io.concordsurge.shared.ipc.ICoreCallback;

interface ICoreService {
    void registerCallback(ICoreCallback callback);
    void unregisterCallback(ICoreCallback callback);
    void setUiVisible(boolean visible);

    String getStatusJson();
    String getMemorySnapshotJson();
    String getTrafficSnapshotJson();

    String startVpn();
    String stopVpn();

    String getProfileMetaJson();
    String readActiveProfileYaml();
    String saveAndApplyProfile(String name, String yamlContent);

    String setMode(String mode);
    String setMitmCapture(boolean enabled);
    String releaseMemory();

    String queryRequestsJson(String query, boolean activeOnly, int limit, int offset);
    String queryDnsJson(String query, int limit, int offset);
    void clearObservabilityHistory();

    String invokeRpc(String method, String paramsJson);
    ParcelFileDescriptor invokeRpcLargePayload(String method, String paramsJson);
}
