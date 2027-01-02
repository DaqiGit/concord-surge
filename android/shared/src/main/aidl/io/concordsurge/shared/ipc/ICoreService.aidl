package io.concordsurge.shared.ipc;

import io.concordsurge.shared.ipc.ICoreCallback;
import io.concordsurge.shared.ipc.LargeText;

interface ICoreService {
    void registerCallback(ICoreCallback callback);
    void unregisterCallback(ICoreCallback callback);
    void setUiVisible(boolean visible);

    String getStatusJson();
    String getMemorySnapshotJson();

    String startVpn();
    String stopVpn();

    /** Serves the profile's local ports without a VPN. */
    String startLocalProxy();
    String stopLocalProxy();
    /** Writes `mixed-port` into the active profile. */
    String setMixedPort(int port);
    LargeText getWarningsJson();

    String getProfileMetaJson();
    String saveAndApplyProfile(String name, in LargeText yamlContent);

    String setMode(String mode);
    String setMitmCapture(boolean enabled);
    String releaseMemory();

    LargeText queryRequestsFilteredJson(String query, String filterMode, int limit, int offset);
    String getRequestByIdJson(long id);
    LargeText getDnsByIdsJson(in long[] ids);
    LargeText queryDnsFilteredJson(String query, String filterMode, int limit, int offset);
    String closeConnection(long id);
    void clearObservabilityHistory();
    LargeText getPolicyStatsJson();
    LargeText getPolicyStatsSummaryJson();
    void resetPolicyStats();

    String syncMitmTrustJson();
    String prependRuleAndApply(String ruleLine);
    String addTemporaryRuleJson(String ruleLine);
    String bypassAppInPerAppJson(String packageName);
    String getMitmConfigJson();
    String updateMitmConfigAndApply(boolean enable, boolean decryptTls, String caFingerprint, in String[] hostnames);

    // Surge / Loon / QX / Stash MITM modules
    LargeText listMitmModulesJson();
    String installMitmModuleFromUrlJson(String url, String customName);
    String installMitmModuleTextJson(String name, in LargeText text, String sourceUrl);
    String setMitmModuleEnabledJson(String name, boolean enabled);
    String updateMitmModuleJson(String name);
    String deleteMitmModuleJson(String name);

    // Stage 3: Multi-profile & remote subscription management
    LargeText listProfilesJson();
    String createBlankProfileJson(String name);
    String importSubscriptionJson(String name, String url);
    String updateSubscriptionJson(String profileId);
    String importLocalProfileJson(String name, in LargeText yamlContent);
    String switchProfileJson(String profileId);
    String renameProfileJson(String profileId, String newName);
    String duplicateProfileJson(String profileId);
    String deleteProfileJson(String profileId);
    LargeText readProfileYaml(String profileId);
    String saveProfileYamlById(String profileId, in LargeText yamlContent);

    // Stage 3: Policy groups, nodes, lossless CRUD, links & streaming delay tests
    LargeText getProxyOverviewJson();
    String selectProxyJson(String groupName, String proxyName);
    String testProxyDelayJson(String proxyName, String url, int timeoutMs);
    String startDelayRun(String runId, in LargeText proxiesJson, String url, int timeoutMs);
    void cancelDelayRun(String runId);

    LargeText getNodeEditDataJson(String nodeName);
    String upsertNodeFromPatchJson(String originalName, String patchJson, in String[] removedKeys, in String[] targetGroups);
    String upsertNodeFromYamlJson(String originalName, in LargeText nodeYaml, in String[] targetGroups);
    String duplicateNodeJson(String nodeName);
    String getNodeReferencesJson(String nodeName);
    String deleteNodeJson(String nodeName);
    LargeText decodeShareLinksJson(in LargeText lines);
    String importDecodedNodesJson(in LargeText proxiesJsonArray, in String[] targetGroups);
    String encodeNodeLinkJson(String nodeName);

    // Policy group CRUD
    LargeText getProxyGroupEditDataJson(String groupName);
    String upsertProxyGroupJson(String originalName, in LargeText draftJson);
    String deleteProxyGroupJson(String groupName);

    // Stage 3: Rules overview & CRUD
    LargeText getRulesOverviewJson();
    /** `baseDigest` is the `rulesDigest` of the overview the edit started from. */
    String saveRulesListJson(in LargeText rulesJson, String baseDigest);

    // Proxy and rule providers
    LargeText listProvidersJson();
    String updateProviderJson(String name);
    String updateAllProvidersJson();
    String healthCheckProviderJson(String name);

    LargeText invokeRpc(String method, String paramsJson);

    // Stage 4: settings, per-app proxy and core logs
    String getSettingsJson();
    String setMemoryBudget(String budget);
    String setHistoryLimits(int maxRequests, int maxDns);
    String setPerAppConfig(in LargeText configJson);
    String setDnsMode(String mode);
    String setIpv6Mode(String mode);
    String setThemeMode(String mode);
    String resetTraffic();
    void setLogWatch(boolean enabled);
    LargeText queryLogsJson(long afterSeq);
    void clearLogs();

    // Remote HTTP / MCP controller
    String getControllerStateJson();
    String updateControllerConfigJson(String patchJson);
    String regenerateControllerTokenJson();

    // DNS full config editor
    LargeText getDnsConfigJson();
    String updateDnsConfigJson(in LargeText configJson);

    // Tailscale (Concord mesh.tailscale)
    LargeText getTailscaleOverviewJson();
    String updateTailscaleConfigJson(in LargeText configJson);
    String tailscaleLoginJson();
    String tailscaleLogoutJson();
    String tailscalePingJson(String addr, int timeoutMs);

    // Appended last so existing Binder transaction ids stay unchanged.
    String setThemePalette(String palette);
    String getMitmTrustJson(boolean forceRefresh);
    LargeText getStormMatcherRulesJson();
    LargeText listProfileHistoryJson(String profileId);
    LargeText getProfileHistoryDiffJson(String profileId, String versionId);
    String rollbackProfileHistoryJson(String profileId, String versionId);
    LargeText readMitmModuleArgumentsJson(String moduleName);
    String saveMitmModuleArgumentsJson(String moduleName, in LargeText argumentsJson);
    LargeText getPendingSubscriptionUpdatePreviewJson(String profileId);
    String confirmSubscriptionUpdateJson(String profileId);
    void cancelPendingSubscriptionUpdate(String profileId);
    String setSmartUrlTest(boolean enabled);
    String setRejectDropMode(String mode);
    String setQuicBlockMode(String mode);

    // --- Package B ---
    LargeText queryUsageStatsJson(int days);
    String clearUsageStatsJson();

    // --- Package C ---
    LargeText getMitmAdvancedConfigJson();
    String saveMitmAdvancedConfigJson(in LargeText updateJson);
    LargeText readMitmModuleViewJson(String moduleName);
    LargeText listNetworkScriptsJson();

    // --- Package D ---
    String setSubscriptionAutoUpdateJson(boolean enabled, String mode);
    String runAutoSubscriptionUpdatesJson(boolean forceAllDue);
    String getLanProxyConfigJson();
    String updateLanProxyConfigJson(boolean allowLan, String bindAddress, String username, String password);
    String createBackupToFileJson(String destPath, String password, boolean includeCaKey, in LargeText uiPrefsJson);
    LargeText restoreBackupFromFileJson(String srcPath, String password);
    LargeText restoreBackupFromFileWithOptionsJson(String srcPath, String password, boolean restoreCaKey);
    String setMitmModuleEnabledWithConsentJson(String name, boolean enabled, String consentSha256);
}
