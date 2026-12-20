/*
 * TipFree Kill Switch guard — Windows Filtering Platform (WFP) helper.
 *
 * Adapted from UAC-SNI-Spoofer-Windows 1.1.4 tools/pow-guard.c by
 * Floxu1 (https://github.com/Floxu1/UAC-SNI-Spoofer-Windows),
 * licensed under the GNU General Public License v3.0 (see LICENSE).
 * Changes for TipFree: one guard for every free engine (Auto, TIP
 * TIP PoW, Tor+WebTunnel, Geph) instead of PoW only, the allowed-helper list and the TUN interface alias
 * come from the command line, and a PING liveness command was added.
 * No Xray/Pattern/SNI code is included.
 *
 * Protocol (stdin/stdout, one reply line per command):
 *   tipfree-wfp-guard.exe [--tun-alias <alias>]
 *                         [--connect-app <TipFree.exe>] <helper.exe> [...]
 *       Opens a DYNAMIC WFP session and installs, in one transaction,
 *       at ALE_AUTH_CONNECT v4+v6 in its own sublayer:
 *         permit loopback, permit DHCP (svchost, UDP 68->67 / 546->547),
 *         permit each listed helper executable, permit the connect
 *         app (TipFree.exe itself: its in-process scans / account PoW /
 *         DNS are the bootstrap), permit the Windows DNS Client
 *         (svchost UDP/TCP -> 53) so helpers can resolve broker and
 *         bridge hostnames during bootstrap, block everything else.
 *         The DNS permit is connecting-phase only: SEAL/BLOCK remove
 *         it with the connect-app permit, so sealed DNS never leaks.
 *       Replies "OK" (or "ERROR <hex>"), then reads commands:
 *         CONNECT - connecting phase: permit connect app + DNS
 *                   client + svchost bootstrap extras (mDNS/LLMNR,
 *                   DoT, NCSI/CRL HTTP), seal TUN (initial state;
 *                   explicit user retry re-enters it)
 *         SEAL    - connected: remove the connect-app and svchost
 *                   bootstrap permits AND permit the TUN interface
 *                   in one transaction; the DNS-client permit stays
 *                   only while TUN is permitted (the query routes
 *                   into the TUN and is hijacked, helpers keep
 *                   re-resolving), so only helpers + TUN + loopback
 *                   + DHCP + NDP + TUN-routed DNS can egress
 *         TUN     - legacy spelling of SEAL
 *         BLOCK   - remove the TUN and DNS permits, connect app
 *                   stays sealed (engine/output died: no leak, no
 *                   bootstrap, no DNS-name leak)
 *         PING    - liveness, replies OK
 *       EOF on stdin (clean quit, crash of the parent via the
 *       kill-on-close job, or this process dying) closes the dynamic
 *       session, which deletes every filter and restores the internet.
 *   tipfree-wfp-guard.exe --check [<helper.exe> ...]
 *       Builds the same policy inside a transaction and ABORTS it:
 *       proves WFP access + policy validity without ever blocking.
 *   tipfree-wfp-guard.exe --version   ->  "tipfree-wfp/1"
 *
 * Requires administrator rights (FwpmEngineOpen0). Without them the
 * helper replies ERROR and exits; the app must show that honestly and
 * never claim the Kill Switch is active.
 */
#define WIN32_LEAN_AND_MEAN
#include <winsock2.h>
#include <windows.h>
#include <initguid.h>
#include <fwpmu.h>
#include <iphlpapi.h>
#include <stdio.h>
#include <string.h>
#include <wchar.h>

static const GUID *const layers[] = {
    &FWPM_LAYER_ALE_AUTH_CONNECT_V4,
    &FWPM_LAYER_ALE_AUTH_CONNECT_V6,
};

static DWORD add_filter(HANDLE engine, const GUID *sublayer, const GUID *layer,
                        FWP_ACTION_TYPE action, FWPM_FILTER_CONDITION0 *conditions,
                        UINT32 count, UINT64 *id)
{
    FWPM_FILTER0 filter = {0};
    filter.displayData.name = L"TipFree Kill Switch egress guard";
    filter.layerKey = *layer;
    filter.subLayerKey = *sublayer;
    filter.weight.type = FWP_UINT8;
    /* Permits outrank the block inside our sublayer; the block is hard
       (CLEAR_ACTION_RIGHT) so a lower sublayer cannot re-permit it. */
    filter.weight.uint8 = action == FWP_ACTION_BLOCK ? 0 : 15;
    filter.action.type = action;
    if (action == FWP_ACTION_BLOCK)
        filter.flags = FWPM_FILTER_FLAG_CLEAR_ACTION_RIGHT;
    filter.filterCondition = conditions;
    filter.numFilterConditions = count;
    return FwpmFilterAdd0(engine, &filter, NULL, id);
}

static DWORD add_base_policy(HANDLE engine, const GUID *key, int argc,
                             wchar_t **argv, int first_app)
{
    DWORD result = ERROR_SUCCESS;
    for (size_t i = 0; i < ARRAYSIZE(layers) && result == ERROR_SUCCESS; ++i) {
        FWPM_FILTER_CONDITION0 flags = {0};
        flags.fieldKey = FWPM_CONDITION_FLAGS;
        flags.matchType = FWP_MATCH_FLAGS_ALL_SET;
        flags.conditionValue.type = FWP_UINT32;
        flags.conditionValue.uint32 = FWP_CONDITION_FLAG_IS_LOOPBACK;
        result = add_filter(engine, key, layers[i], FWP_ACTION_PERMIT, &flags, 1, NULL);
        if (result != ERROR_SUCCESS)
            break;

        /* Keep DHCP address acquisition possible without permitting DNS. */
        wchar_t service_path[MAX_PATH];
        const UINT length = GetSystemDirectoryW(service_path, ARRAYSIZE(service_path));
        if (length == 0 || length + ARRAYSIZE(L"\\svchost.exe") > ARRAYSIZE(service_path))
            return ERROR_INSUFFICIENT_BUFFER;
        if (wcscat_s(service_path, ARRAYSIZE(service_path), L"\\svchost.exe") != 0)
            return ERROR_INSUFFICIENT_BUFFER;
        FWP_BYTE_BLOB *service_app = NULL;
        result = FwpmGetAppIdFromFileName0(service_path, &service_app);
        if (result != ERROR_SUCCESS)
            break;
        FWPM_FILTER_CONDITION0 dhcp[4] = {0};
        dhcp[0].fieldKey = FWPM_CONDITION_IP_PROTOCOL;
        dhcp[0].conditionValue.type = FWP_UINT8;
        dhcp[0].conditionValue.uint8 = IPPROTO_UDP;
        dhcp[1].fieldKey = FWPM_CONDITION_IP_LOCAL_PORT;
        dhcp[1].conditionValue.type = FWP_UINT16;
        dhcp[1].conditionValue.uint16 = i == 0 ? 68 : 546;
        dhcp[2].fieldKey = FWPM_CONDITION_IP_REMOTE_PORT;
        dhcp[2].conditionValue.type = FWP_UINT16;
        dhcp[2].conditionValue.uint16 = i == 0 ? 67 : 547;
        dhcp[3].fieldKey = FWPM_CONDITION_ALE_APP_ID;
        dhcp[3].conditionValue.type = FWP_BYTE_BLOB_TYPE;
        dhcp[3].conditionValue.byteBlob = service_app;
        result = add_filter(engine, key, layers[i], FWP_ACTION_PERMIT, dhcp, 4, NULL);
        FwpmFreeMemory0((void **)&service_app);
        if (result != ERROR_SUCCESS)
            break;

        /* Only the engine/output helpers may egress directly. */
        for (int arg = first_app; arg < argc && result == ERROR_SUCCESS; ++arg) {
            FWP_BYTE_BLOB *app_id = NULL;
            result = FwpmGetAppIdFromFileName0(argv[arg], &app_id);
            if (result == ERROR_SUCCESS) {
                FWPM_FILTER_CONDITION0 app = {0};
                app.fieldKey = FWPM_CONDITION_ALE_APP_ID;
                app.conditionValue.type = FWP_BYTE_BLOB_TYPE;
                app.conditionValue.byteBlob = app_id;
                result = add_filter(engine, key, layers[i], FWP_ACTION_PERMIT, &app, 1, NULL);
                FwpmFreeMemory0((void **)&app_id);
            }
        }
        if (result == ERROR_SUCCESS)
            result = add_filter(engine, key, layers[i], FWP_ACTION_BLOCK, NULL, 0, NULL);
    }
    return result;
}

static DWORD add_app_permit(HANDLE engine, const GUID *key,
                            const GUID *layer, const wchar_t *path,
                            UINT64 *id)
{
    FWP_BYTE_BLOB *app_id = NULL;
    DWORD result = FwpmGetAppIdFromFileName0(path, &app_id);
    if (result != ERROR_SUCCESS)
        return result;
    FWPM_FILTER_CONDITION0 app = {0};
    app.fieldKey = FWPM_CONDITION_ALE_APP_ID;
    app.conditionValue.type = FWP_BYTE_BLOB_TYPE;
    app.conditionValue.byteBlob = app_id;
    result = add_filter(engine, key, layer, FWP_ACTION_PERMIT, &app, 1, id);
    FwpmFreeMemory0((void **)&app_id);
    return result;
}

/* svchost-scoped permits. The Windows DNS Client resolves broker /
 * bridge hostnames for the helpers: UDP+TCP to remote port 53 in the
 * connecting phase AND while the TUN is permitted (sealed: the query
 * routes into the TUN and hijack-dns answers it; BLOCK removes it so
 * a dead tunnel never leaks DNS names). The connecting phase also
 * permits the other svchost bootstrap paths helpers trigger through
 * the OS: mDNS (UDP 5353), LLMNR (UDP 5355), DNS-over-TLS (TCP 853)
 * and the NCSI / certificate-revocation HTTP check (TCP 80). All are
 * svchost-only, so no user application gains egress. */
static DWORD add_svchost_permit(HANDLE engine, const GUID *key,
                                const GUID *layer, UINT8 protocol,
                                UINT16 remote_port, UINT64 *id)
{
    wchar_t service_path[MAX_PATH];
    const UINT length = GetSystemDirectoryW(service_path,
                                            ARRAYSIZE(service_path));
    if (length == 0 ||
        length + ARRAYSIZE(L"\\svchost.exe") > ARRAYSIZE(service_path))
        return ERROR_INSUFFICIENT_BUFFER;
    if (wcscat_s(service_path, ARRAYSIZE(service_path),
                 L"\\svchost.exe") != 0)
        return ERROR_INSUFFICIENT_BUFFER;
    FWP_BYTE_BLOB *service_app = NULL;
    DWORD result = FwpmGetAppIdFromFileName0(service_path, &service_app);
    if (result != ERROR_SUCCESS)
        return result;
    FWPM_FILTER_CONDITION0 cond[3] = {0};
    cond[0].fieldKey = FWPM_CONDITION_IP_PROTOCOL;
    cond[0].conditionValue.type = FWP_UINT8;
    cond[0].conditionValue.uint8 = protocol;
    cond[1].fieldKey = FWPM_CONDITION_IP_REMOTE_PORT;
    cond[1].conditionValue.type = FWP_UINT16;
    cond[1].conditionValue.uint16 = remote_port;
    cond[2].fieldKey = FWPM_CONDITION_ALE_APP_ID;
    cond[2].conditionValue.type = FWP_BYTE_BLOB_TYPE;
    cond[2].conditionValue.byteBlob = service_app;
    result = add_filter(engine, key, layer, FWP_ACTION_PERMIT,
                        cond, 3, id);
    FwpmFreeMemory0((void **)&service_app);
    return result;
}

static DWORD add_dns_permits(HANDLE engine, const GUID *key,
                             const GUID *layer, UINT64 ids[2])
{
    DWORD result = add_svchost_permit(engine, key, layer, IPPROTO_UDP,
                                      53, &ids[0]);
    if (result == ERROR_SUCCESS)
        result = add_svchost_permit(engine, key, layer, IPPROTO_TCP,
                                    53, &ids[1]);
    return result;
}

static DWORD add_svchost_bootstrap_permits(HANDLE engine,
                                           const GUID *key,
                                           const GUID *layer,
                                           UINT64 ids[4])
{
    static const struct { UINT8 protocol; UINT16 port; } extras[4] = {
        { IPPROTO_UDP, 5353 },  /* mDNS */
        { IPPROTO_UDP, 5355 },  /* LLMNR */
        { IPPROTO_TCP, 853 },   /* DNS-over-TLS */
        { IPPROTO_TCP, 80 },    /* NCSI / CRL-OCSP HTTP check */
    };
    DWORD result = ERROR_SUCCESS;
    for (size_t i = 0; i < 4 && result == ERROR_SUCCESS; ++i)
        result = add_svchost_permit(engine, key, layer,
                                    extras[i].protocol, extras[i].port,
                                    &ids[i]);
    return result;
}

/* IPv6 neighbour discovery (RS/RA/NS/NA) has no owning application;
 * blocking it breaks the v6 stack itself under the guard. Base
 * permit, ICMPv6 types 133-136 only — echo stays blocked. */
static DWORD add_ndp_permits(HANDLE engine, const GUID *key)
{
    DWORD result = ERROR_SUCCESS;
    for (UINT16 type = 133; type <= 136 && result == ERROR_SUCCESS;
         ++type) {
        FWPM_FILTER_CONDITION0 cond[2] = {0};
        cond[0].fieldKey = FWPM_CONDITION_IP_PROTOCOL;
        cond[0].conditionValue.type = FWP_UINT8;
        cond[0].conditionValue.uint8 = IPPROTO_ICMPV6;
        cond[1].fieldKey = FWPM_CONDITION_ICMP_TYPE;
        cond[1].conditionValue.type = FWP_UINT16;
        cond[1].conditionValue.uint16 = type;
        result = add_filter(engine, key,
                            &FWPM_LAYER_ALE_AUTH_CONNECT_V6,
                            FWP_ACTION_PERMIT, cond, 2, NULL);
    }
    return result;
}

/* One transaction per phase change: the connect-app permit and the
 * TUN permit swap atomically, so there is no instant where both the
 * app bootstrap and the tunnel are open, and none where a proven
 * tunnel is left without its permit. */
static DWORD set_phase(HANDLE engine, const GUID *key, NET_LUID luid,
                       UINT64 tun_ids[2], const wchar_t *connect_app,
                       UINT64 app_ids[2], UINT64 dns_ids[2][2],
                       UINT64 extra_ids[2][4],
                       BOOL want_app, BOOL want_tun, BOOL want_dns,
                       BOOL want_extra)
{
    DWORD result = FwpmTransactionBegin0(engine, 0);
    if (result != ERROR_SUCCESS)
        return result;
    UINT64 next_tun[2] = {0};
    UINT64 next_app[2] = {0};
    UINT64 next_dns[2][2] = {{0}};
    UINT64 next_extra[2][4] = {{0}};
    for (size_t i = 0; i < ARRAYSIZE(layers) && result == ERROR_SUCCESS; ++i) {
        if (tun_ids[i])
            result = FwpmFilterDeleteById0(engine, tun_ids[i]);
        if (result == ERROR_SUCCESS && app_ids[i])
            result = FwpmFilterDeleteById0(engine, app_ids[i]);
        for (size_t j = 0; j < 2 && result == ERROR_SUCCESS; ++j)
            if (dns_ids[i][j])
                result = FwpmFilterDeleteById0(engine, dns_ids[i][j]);
        for (size_t j = 0; j < 4 && result == ERROR_SUCCESS; ++j)
            if (extra_ids[i][j])
                result = FwpmFilterDeleteById0(engine, extra_ids[i][j]);
        if (result == ERROR_SUCCESS && want_tun && luid.Value) {
            FWPM_FILTER_CONDITION0 route = {0};
            route.fieldKey = FWPM_CONDITION_IP_NEXTHOP_INTERFACE;
            route.conditionValue.type = FWP_UINT64;
            route.conditionValue.uint64 = &luid.Value;
            result = add_filter(engine, key, layers[i], FWP_ACTION_PERMIT,
                                &route, 1, &next_tun[i]);
        }
        if (result == ERROR_SUCCESS && want_app && connect_app)
            result = add_app_permit(engine, key, layers[i], connect_app,
                                    &next_app[i]);
        /* DNS client: connecting, and sealed while TUN is up (the
           query routes into the TUN and is hijacked). BLOCK drops
           it, so a dead tunnel never leaks DNS names. */
        if (result == ERROR_SUCCESS && want_dns)
            result = add_dns_permits(engine, key, layers[i], next_dns[i]);
        /* svchost bootstrap extras: connecting phase only. */
        if (result == ERROR_SUCCESS && want_extra)
            result = add_svchost_bootstrap_permits(engine, key,
                                                   layers[i],
                                                   next_extra[i]);
    }
    if (result == ERROR_SUCCESS)
        result = FwpmTransactionCommit0(engine);
    if (result != ERROR_SUCCESS) {
        FwpmTransactionAbort0(engine);
        return result;
    }
    tun_ids[0] = next_tun[0];
    tun_ids[1] = next_tun[1];
    app_ids[0] = next_app[0];
    app_ids[1] = next_app[1];
    dns_ids[0][0] = next_dns[0][0];
    dns_ids[0][1] = next_dns[0][1];
    dns_ids[1][0] = next_dns[1][0];
    dns_ids[1][1] = next_dns[1][1];
    for (size_t i = 0; i < 2; ++i)
        for (size_t j = 0; j < 4; ++j)
            extra_ids[i][j] = next_extra[i][j];
    return ERROR_SUCCESS;
}

static void reply(DWORD error)
{
    if (error == ERROR_SUCCESS)
        puts("OK");
    else
        printf("ERROR %08lX\n", error);
    fflush(stdout);
}

int wmain(int argc, wchar_t **argv)
{
    if (argc == 2 && wcscmp(argv[1], L"--version") == 0) {
        puts("tipfree-wfp/1");
        return 0;
    }
    const wchar_t *tun_alias = L"TipFree";
    const wchar_t *connect_app = NULL;
    int first = 1;
    BOOL check = FALSE;
    if (first < argc && wcscmp(argv[first], L"--check") == 0) {
        check = TRUE;
        first++;
    }
    for (;;) {
        if (first + 1 < argc && wcscmp(argv[first], L"--tun-alias") == 0) {
            tun_alias = argv[first + 1];
            first += 2;
        } else if (first + 1 < argc &&
                   wcscmp(argv[first], L"--connect-app") == 0) {
            connect_app = argv[first + 1];
            first += 2;
        } else {
            break;
        }
    }
    if (!check && first >= argc) {
        fprintf(stderr,
                "usage: tipfree-wfp-guard.exe [--tun-alias <alias>] "
                "[--connect-app <TipFree.exe>] "
                "<helper.exe> [...]\n"
                "       tipfree-wfp-guard.exe --check [<helper.exe> ...]\n");
        return 2;
    }

    HANDLE engine = NULL;
    FWPM_SESSION0 session = {0};
    /* Dynamic session: every filter dies with this process/session,
       so a crash can never leave the machine permanently blocked. */
    session.flags = FWPM_SESSION_FLAG_DYNAMIC;
    session.txnWaitTimeoutInMSec = 5000;
    session.displayData.name = L"TipFree Kill Switch (active session)";
    DWORD error = FwpmEngineOpen0(NULL, RPC_C_AUTHN_WINNT, NULL, &session, &engine);
    if (error != ERROR_SUCCESS) {
        reply(error);
        return 1;
    }
    FWPM_SUBLAYER0 sublayer = {0};
    RPC_STATUS guid_error = UuidCreate(&sublayer.subLayerKey);
    if (guid_error != RPC_S_OK && guid_error != RPC_S_UUID_LOCAL_ONLY) {
        reply(guid_error);
        FwpmEngineClose0(engine);
        return 1;
    }
    sublayer.displayData.name = L"TipFree Kill Switch egress guard";
    sublayer.weight = 0xF000;
    UINT64 tun_ids[2] = {0};
    UINT64 app_ids[2] = {0};
    UINT64 dns_ids[2][2] = {{0}};
    UINT64 extra_ids[2][4] = {{0}};
    error = FwpmTransactionBegin0(engine, 0);
    if (error == ERROR_SUCCESS) {
        error = FwpmSubLayerAdd0(engine, &sublayer, NULL);
        if (error == ERROR_SUCCESS)
            error = add_base_policy(engine, &sublayer.subLayerKey, argc, argv, first);
        if (error == ERROR_SUCCESS)
            error = add_ndp_permits(engine, &sublayer.subLayerKey);
        /* Connecting phase from the first instant: TipFree.exe may
         * bootstrap (scans/PoW/DNS) and the svchost DNS/bootstrap
         * paths helpers trigger through the OS are permitted —
         * even when no connect app was given (3.2.7: the DNS permit
         * used to be skipped entirely in that case, sealing Geph/
         * Tor name resolution). Everything else stays blocked. */
        for (size_t i = 0; i < ARRAYSIZE(layers) &&
             error == ERROR_SUCCESS; ++i) {
            if (connect_app)
                error = add_app_permit(engine, &sublayer.subLayerKey,
                                       layers[i], connect_app,
                                       &app_ids[i]);
            if (error == ERROR_SUCCESS)
                error = add_dns_permits(engine, &sublayer.subLayerKey,
                                        layers[i], dns_ids[i]);
            if (error == ERROR_SUCCESS)
                error = add_svchost_bootstrap_permits(
                    engine, &sublayer.subLayerKey, layers[i],
                    extra_ids[i]);
        }
        if (error == ERROR_SUCCESS && !check)
            error = FwpmTransactionCommit0(engine);
        if (error != ERROR_SUCCESS || check)
            FwpmTransactionAbort0(engine);
    }
    reply(error);

    if (error == ERROR_SUCCESS && !check) {
        char input[32];
        while (fgets(input, sizeof(input), stdin)) {
            NET_LUID luid = {0};
            if (strcmp(input, "SEAL\n") == 0 ||
                strcmp(input, "TUN\n") == 0) {
                error = ConvertInterfaceAliasToLuid(tun_alias, &luid);
                if (error == ERROR_SUCCESS)
                    error = set_phase(engine, &sublayer.subLayerKey, luid,
                                      tun_ids, connect_app, app_ids,
                                      dns_ids, extra_ids,
                                      FALSE, TRUE, TRUE, FALSE);
            } else if (strcmp(input, "CONNECT\n") == 0) {
                error = set_phase(engine, &sublayer.subLayerKey, luid,
                                  tun_ids, connect_app, app_ids,
                                  dns_ids, extra_ids,
                                  TRUE, FALSE, TRUE, TRUE);
            } else if (strcmp(input, "BLOCK\n") == 0) {
                error = set_phase(engine, &sublayer.subLayerKey, luid,
                                  tun_ids, connect_app, app_ids,
                                  dns_ids, extra_ids,
                                  FALSE, FALSE, FALSE, FALSE);
            } else if (strcmp(input, "PING\n") == 0) {
                error = ERROR_SUCCESS;
            } else {
                error = ERROR_INVALID_PARAMETER;
            }
            reply(error);
        }
    }
    FwpmEngineClose0(engine);
    return error == ERROR_SUCCESS ? 0 : 1;
}
