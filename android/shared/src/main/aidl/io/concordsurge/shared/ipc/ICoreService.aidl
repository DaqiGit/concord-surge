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
    String queryRequestsFilteredJson(String query, String filterMode, int limit, int offset);
    String getRequestByIdJson(long id);
    String getDnsByIdsJson(in long[] ids);
    String queryDnsJson(String query, int limit, int offset);
    String queryDnsFilteredJson(String query, String filterMode, int limit, int offset);
    String closeConnection(long id);
    void clearObservabilityHistory();

    String syncMitmTrustJson();
    String prependRuleAndApply(String ruleLine);
    String getMitmConfigJson();
    String updateMitmConfigAndApply(boolean enable, boolean decryptTls, String caFingerprint, in String[] hostnames);

    // Stage 3: Multi-profile & remote subscription management
    String listProfilesJson();
    String createBlankProfileJson(String name);
    String importSubscriptionJson(String name, String url);
    String updateSubscriptionJson(String profileId);
    String importLocalProfileJson(String name, String yamlContent);
    String switchProfileJson(String profileId);
    String renameProfileJson(String profileId, String newName);
    String duplicateProfileJson(String profileId);
    String deleteProfileJson(String profileId);
    ParcelFileDescriptor readProfileYamlPipe(String profileId);
    String saveProfileYamlById(String profileId, String yamlContent);

    // Stage 3: Policy groups, nodes, lossless CRUD, links & streaming delay tests
    String getProxyOverviewJson();
    String selectProxyJson(String groupName, String proxyName);
    String testProxyDelayJson(String proxyName, String url, int timeoutMs);
    String startDelayRun(String runId, in String[] proxies, String url, int timeoutMs);
    void cancelDelayRun(String runId);

    String getNodeEditDataJson(String nodeName);
    String upsertNodeFromPatchJson(String originalName, String patchJson, in String[] removedKeys, in String[] targetGroups);
    String upsertNodeFromYamlJson(String originalName, String nodeYaml, in String[] targetGroups);
    String duplicateNodeJson(String nodeName);
    String deleteNodeJson(String nodeName);
    String decodeShareLinksJson(in String[] lines);
    String importDecodedNodesJson(String proxiesJsonArray, in String[] targetGroups);
    String encodeNodeLinkJson(String nodeName);

    // Stage 3: Rules overview & CRUD
    String getRulesOverviewJson();
    String saveRulesListJson(in String[] rules);

    String invokeRpc(String method, String paramsJson);
    ParcelFileDescriptor invokeRpcLargePayload(String method, String paramsJson);
}
