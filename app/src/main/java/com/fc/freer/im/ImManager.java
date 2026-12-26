package com.fc.freer.im;

import static com.fc.fc_ajdk.constants.FieldNames.ROOM;
import static com.fc.fc_ajdk.constants.FieldNames.SQUARE;
import static com.fc.fc_ajdk.constants.FieldNames.TEAM;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import com.fc.fc_ajdk.core.crypto.Decryptor;
import com.fc.fc_ajdk.call.CallSignal;
import com.fc.fc_ajdk.data.fcData.ContentType;
import com.fc.fc_ajdk.data.fcData.MessageAmend;
import com.fc.freer.call.CallSignaller;
import com.fc.fc_ajdk.data.fcData.Conversation;
import com.fc.fc_ajdk.data.fcData.DockItem;
import com.fc.fc_ajdk.data.fcData.ImMessage;
import com.fc.fc_ajdk.data.fcData.ImMessageBody;
import com.fc.fc_ajdk.data.fcData.ImType;
import com.fc.fc_ajdk.data.fcData.MessageStatus;
import com.fc.fc_ajdk.data.fcData.RequestType;
import com.fc.fc_ajdk.data.fcData.Room;
import com.fc.fc_ajdk.data.fcData.TalkPartner;
import com.fc.fc_ajdk.data.feipData.Square;
import com.fc.fc_ajdk.data.feipData.Team;
import com.fc.fc_ajdk.db.LocalDB;
import com.fc.fc_ajdk.fapi.client.FapiClient;
import com.fc.fc_ajdk.fudp.node.FudpNode;
import com.fc.fc_ajdk.utils.TimberLogger;
import com.fc.freer.R;
import com.fc.freer.im.dock.DockFetchScheduler;
import com.fc.freer.im.dock.DockItemRouter;
import com.fc.freer.im.dock.DockServiceRegistry;
import com.fc.freer.im.handler.BaseHandler;
import com.fc.freer.im.handler.SquareHandler;
import com.fc.freer.im.handler.P2pHandler;
import com.fc.freer.im.handler.RoomHandler;
import com.fc.freer.im.handler.TeamHandler;
import com.fc.freer.manager.DatabaseManager;

import com.fc.fc_ajdk.core.crypto.Hash;
import com.fc.fc_ajdk.game.GameContent;
import com.fc.fc_ajdk.game.SquareGames;
import com.fc.fc_ajdk.data.fcData.Hat;
import com.fc.fc_ajdk.utils.Hex;
import com.fc.fc_ajdk.utils.JsonUtils;
import com.fc.freer.data.DataSyncManager;
import com.fc.freer.initiate.SettingManager;
import com.fc.freer.manager.ExportMeta;
import com.fc.freer.manager.HatManager;
import com.fc.freer.model.Setting;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Main manager for all instant messaging operations.
 * Coordinates P2P, Group, Team, and Room handlers.
 */
public class ImManager implements BaseHandler.MessageListener, MessageQueue.MessageSender {
    private static final String TAG = "ImManager";
    private static final String MESSAGES_DB = "im_messages";
    private static final String CONVERSATIONS_DB = "im_conversations";
    private static final String TALK_PARTNERS_DB = "im_talk_partners";

    static final int MAX_QUARANTINE_PER_STRANGER = 20;
    static final int MAX_STRANGER_PEERS = 50;
    static final long QUARANTINE_EXPIRY_MS = 30L * 24 * 60 * 60 * 1000; // 30 days
    
    private final Context context;
    private final String liveFid;
    private byte[] userPrikey;
    
    // Database
    private LocalDB<ImMessage> messagesDb;
    /** Target and replay checks on everything that arrives (FIMP0V3 §3.5). */
    private InboundGuard inboundGuard;
    private LocalDB<Conversation> conversationsDb;
    private LocalDB<TalkPartner> talkPartnersDb;
    
    // Handlers
    private P2pHandler p2pHandler;
    private SquareHandler squareHandler;
    private TeamHandler teamHandler;
    private RoomHandler roomHandler;
    
    // Services
    private SymkeyStore symkeyStore;
    private MessageQueue messageQueue;
    private ContactPolicy contactPolicy;
    private HistoryAskStore historyAskStore;

    /** The symkey questions this device has outstanding, and the record of every key moved. */
    private KeyAskStore keyAskStore;
    private KeyLedger keyLedger;

    // DOCK auto-fetch
    private DockServiceRegistry dockRegistry;
    private DockFetchScheduler dockScheduler;
    private DockItemRouter dockRouter;
    
    // Network
    private FudpNode fudpNode;
    private FapiClient fapiClient;
    
    // Threading
    private final ExecutorService executor;
    private final Handler mainHandler;
    
    // Listeners (multi-listener, thread-safe)
    private final List<ImListener> listeners = new CopyOnWriteArrayList<>();
    
    // Stranger peer detection
    private PendingIssueManager pendingIssueManager;
    private StrangerPeerCallback strangerPeerCallback;
    private ChannelSetupCallback channelSetupCallback;

    private boolean initialized = false;
    private volatile boolean channelConfigured = false;
    private volatile boolean channelSetupDismissed = false;

    // DOCK registration: between broadcasting the home.DOCK TX and its on-chain
    // confirmation, IM stays disabled but the setup dialog must be suppressed.
    // We poll the on-chain Freer until DOCK appears or the window expires.
    private volatile boolean registrationPending = false;
    private Runnable dockPollRunnable;
    private static final long DOCK_POLL_INTERVAL_MS = 30_000L;       // re-check every 30s
    private static final long DOCK_REG_EXPIRY_MS = 15 * 60_000L;     // give up after 15 min
    private static final String DOCK_REG_PREFS = "im_dock_registration";
    private static final String KEY_DOCK_REG_TXID = "pending_dock_txid_";
    private static final String KEY_DOCK_REG_SENT_AT = "pending_dock_sent_at_";

    /**
     * Deliver a received message into the normal conversation and notify the UI.
     */
    private void deliverMessage(ImMessage message) {
        // An edit or withdraw that arrived first is waiting for this message.
        applyPendingAmends(message, false);
        messagesDb.put(message.getId(), message);
        addToConversationIndex(message);
        updateConversation(message);
        noteTeamNotification(message);
        // A team's or room's announcement, filed for confirming. Our own (from another
        // device) are confirmed already.
        AnnouncementCenter.note(liveFid, message, message.isOutgoing(liveFid));
        mainHandler.post(() -> {
            for (ImListener l : listeners) l.onMessageReceived(message);
        });
    }

    /**
     * Turn a team invite/transfer notification into a pending issue when it reaches the inbox.
     * <p>
     * These arrive as ordinary P2P text, so an invitation from someone not yet in the address
     * book is quarantined behind the stranger gate like any other first message. It therefore has
     * to be recognised at the point of <b>delivery</b> rather than on receipt: a stranger's
     * invitation only becomes real once the user accepts them, and at that moment it is promoted
     * out of quarantine rather than received afresh. Both paths call this, so the prompt appears
     * either way instead of the invitation quietly becoming a line of chat nobody acts on.
     */
    private void noteTeamNotification(ImMessage message) {
        if (pendingIssueManager == null || !isTeamNotification(message)) return;
        String content = message.getContent();
        boolean transfer = content.startsWith(TEAM_TRANSFER_PREFIX);
        String body = content.substring(
                (transfer ? TEAM_TRANSFER_PREFIX : TEAM_INVITE_PREFIX).length());

        int sep = body.indexOf('|');
        String teamId = sep >= 0 ? body.substring(0, sep) : body;
        String teamName = sep >= 0 ? body.substring(sep + 1) : null;
        if (teamId.isEmpty()) return;

        PendingIssue issue = pendingIssueManager.addTeamInviteIssue(
                message.getSenderId(), teamId, teamName, transfer);
        if (issue == null) return;
        mainHandler.post(() -> {
            for (ImListener l : listeners) l.onTeamNotificationReceived(issue);
        });
    }

    /**
     * Whether a sender should be auto-accepted because they are in the local
     * contacts (address book) and the user enabled "accept strangers in Contacts".
     */
    private boolean isAutoAcceptContact(String senderId) {
        try {
            if (!P2pChatSettingsActivity.isAutoAcceptContacts(context, liveFid)) {
                return false;
            }
            com.fc.freer.manager.ContactManager cm = com.fc.freer.manager.ContactManager.getInstance();
            return cm != null && cm.checkIfFidExisted(senderId);
        } catch (Exception e) {
            TimberLogger.w(TAG, "isAutoAcceptContact failed for %s: %s", senderId, e.getMessage());
            return false;
        }
    }

    /**
     * Accept a previously-unknown sender: whitelist, add as talk partner, and
     * promote any messages already quarantined from them.
     */
    private void acceptStranger(String senderId) {
        String issueId = "STRANGER_PEER_" + senderId;
        if (pendingIssueManager != null && pendingIssueManager.getIssue(issueId) != null) {
            // accept() whitelists, adds the talk partner, promotes quarantined
            // messages and marks the pending issue resolved.
            pendingIssueManager.accept(issueId);
            return;
        }
        contactPolicy.addToWhitelist(senderId);
        TalkPartner partner = new TalkPartner();
        partner.setFid(senderId);
        partner.setAddedAt(System.currentTimeMillis());
        addTalkPartner(partner);
        promoteQuarantinedMessages(senderId);
    }

    /**
     * Surface a stranger-confirmation prompt for the given sender on whichever
     * screen is foreground: the global callback (HomeActivity) and the listener
     * callback (an open ChatActivity). The message stays quarantined until the
     * user accepts.
     */
    private void requestStrangerConfirmation(String senderId) {
        mainHandler.post(() -> {
            if (strangerPeerCallback != null) {
                strangerPeerCallback.onStrangerPeerDetected(senderId);
            }
            for (ImListener l : listeners) l.onStrangerConfirmationRequired(senderId);
        });
    }

    public interface ImListener {
        void onMessageReceived(ImMessage message);
        void onMessageSent(ImMessage message);
        void onConversationUpdated(Conversation conversation);
        void onPresenceChanged(String fid, boolean online);
        void onError(String error);
        default void onStrangerMessageReceived(String senderFid, int totalCount) {}
        /** A first message from an unknown sender needs user confirmation before the conversation starts. */
        default void onStrangerConfirmationRequired(String senderFid) {}
        default void onTeamNotificationReceived(PendingIssue issue) {}
        default void onSymkeyReceived(String entityId, long version) {}
        default void onRoomInfoReceived(String roomId, long symkeyVersion) {}
        default void onMessagesRedecrypted(String entityId, List<ImMessage> messages) {}
        /** A message was edited or withdrawn by its author; redraw its row from this copy. */
        default void onMessageAmended(ImMessage original) {}
        default void onRoomInviteReceived(PendingIssue issue) {}
        /** A new HISTORY_REQUEST issue; its data names the thread as it is on this device. */
        default void onHistoryRequestReceived(PendingIssue issue) {}
        default void onHistoryImported(String fromFid, int count) {}
        /** Shared history could not be downloaded after the automatic attempts. */
        default void onHistoryImportFailed(PendingIssue issue) {}
        default void onChannelNotConfigured(String suggestedDockUrl) {}
        /** Fired when home.DOCK becomes available on-chain (e.g. a pending registration confirmed). */
        default void onChannelConfigured() {}
        /** A fetch from this DOCK just got through ({@code true}) or failed ({@code false}). Any thread. */
        default void onDockReachability(String dockUrl, boolean reachable) {}
    }

    public interface StrangerPeerCallback {
        void onStrangerPeerDetected(String peerFid);
    }

    public interface ChannelSetupCallback {
        /** Fired when home.DOCK is not configured in freer.home. */
        void onChannelNotConfigured(String suggestedDockUrl);
    }
    
    // Voice calls (VOICE_SPEC §3): signalling, and its once-a-second expiry check.
    private CallSignaller callSignaller;
    private java.util.concurrent.ScheduledExecutorService callTicker;
    /** Presence in the live FID's home.ROAD MAP; null until started. */
    private MapPresence mapPresence;

    public ImManager(Context context, String liveFid) {
        this.context = context.getApplicationContext();
        this.liveFid = liveFid;
        this.executor = Executors.newSingleThreadExecutor();
        this.mainHandler = new Handler(Looper.getMainLooper());
    }
    
    /**
     * Initialize the manager.
     */
    public void initialize(byte[] userPrikey) {
        if (initialized) return;
        
        this.userPrikey = userPrikey;
        
        // Initialize databases
        DatabaseManager dbManager = DatabaseManager.getInstance();
        messagesDb = dbManager.getEntityDatabase(liveFid, ImMessage.class, ImMessage.class);
        conversationsDb = dbManager.getEntityDatabase(liveFid, Conversation.class, Conversation.class);
        talkPartnersDb = dbManager.getEntityDatabase(liveFid, TalkPartner.class, TalkPartner.class);
        if (messagesDb == null || conversationsDb == null || talkPartnersDb == null) {
            throw new IllegalStateException("IM databases are not available");
        }
        
        // Initialize services
        symkeyStore = new SymkeyStore(context, liveFid);
        symkeyStore.setUserPrikey(userPrikey);
        
        messageQueue = new MessageQueue(context, liveFid);
        messageQueue.setMessageSender(this);
        messageQueue.setListener(new MessageQueue.QueueListener() {
            @Override
            public void onMessageQueued(ImMessage message) {
                TimberLogger.d(TAG, "Message queued: %s", message.getId());
            }
            
            @Override
            public void onMessageSent(ImMessage message) {
                handleMessageSent(message);
            }
            
            @Override
            public void onMessageFailed(ImMessage message, String reason) {
                handleMessageFailed(message, reason);
            }
        });
        
        contactPolicy = new ContactPolicy(context, liveFid);

        historyAskStore = new HistoryAskStore(liveFid);
        historyAskStore.pruneExpired();

        keyAskStore = new KeyAskStore(liveFid);
        keyAskStore.pruneExpired();
        keyLedger = new KeyLedger(liveFid);

        // Initialize handlers
        p2pHandler = new P2pHandler(context, liveFid);
        squareHandler = new SquareHandler(context, liveFid);
        teamHandler = new TeamHandler(context, liveFid);
        roomHandler = new RoomHandler(context, liveFid);

        // Every handler signs what it sends (FIMP0V3), so every handler needs
        // the private key. P2P also seals each body to its recipient with it.
        p2pHandler.setUserPrikey(userPrikey);
        squareHandler.setUserPrikey(userPrikey);
        teamHandler.setUserPrikey(userPrikey);
        roomHandler.setUserPrikey(userPrikey);
        
        if (userPrikey != null) startCallSignaller(userPrikey);

        // Wire TalkPartner lookup into P2P handler
        p2pHandler.setTalkPartnerProvider(this::getTalkPartner);
        // Let the P2P handler write a freshly-fetched recipient home back so a
        // just-registered (or moved) DOCK is persisted, not re-fetched every send.
        p2pHandler.setTalkPartnerHomeUpdater(this::updateTalkPartnerHome);
        
        // Set up handler listeners
        p2pHandler.setMessageListener(this);
        squareHandler.setMessageListener(this);
        teamHandler.setMessageListener(this);
        roomHandler.setMessageListener(this);

        // Route ROOM_INFO and SYMKEY through the queue so failed deliveries are
        // retried automatically (e.g. when the recipient's DOCK is temporarily down).
        // isRoomControlType() covers both types, so send() skips DB/conversation indexing.
        BaseHandler.P2pSender p2pSender = message -> {
            // Key material, and asks for it, also leave at once on every channel: a rotated
            // key must reach members in seconds, not at their next DOCK check (VOICE_SPEC
            // §4.5). Same message id, so the queue's DOCK copy is a duplicate the receiver drops.
            boolean urgent = message != null && message.getType() == ImType.P2P
                    && (message.getContentType() == ContentType.ROOM_INFO || message.getContentType() == ContentType.SYMKEY);
            if (urgent) {
                if (!message.hasFudpId() && fudpNode != null) message.setIdFromLong(fudpNode.generateMessageId());
                message.setSenderId(liveFid);
                executor.execute(() -> {
                    boolean any = p2pHandler.sendOnEveryChannel(message, false);
                    TimberLogger.i(TAG, "Key message %s (%s) to %s, sent at once: %s", message.getId(),
                            message.getContentType(), message.getTargetId(), any);
                });
            }
            send(message);
            return MessageQueue.SendResult.SUCCESS;
        };
        teamHandler.setP2pSender(p2pSender);
        roomHandler.setP2pSender(p2pSender);
        // P2P uses the same hook for delivery/read receipts. They are the only
        // signal that advances a sent message past SENT and nothing reissues a
        // lost one, so they need the queue's persistence and retry rather than
        // a one-shot direct send. send() skips DB/conversation indexing for
        // RECEIPT, so queueing them adds no chat-list noise.
        p2pHandler.setP2pSender(p2pSender);

        BaseHandler.SymkeyRequester requester = this::requestSymkey;
        teamHandler.setSymkeyRequester(requester);
        roomHandler.setSymkeyRequester(requester);

        teamHandler.setKeyLedger(keyLedger);
        roomHandler.setKeyLedger(keyLedger);
        teamHandler.setKeyAskStore(keyAskStore);
        roomHandler.setKeyAskStore(keyAskStore);

        roomHandler.setControlMessageSender(this::send);

        // Initialize DOCK auto-fetch components
        dockRegistry = new DockServiceRegistry(liveFid);
        dockScheduler = new DockFetchScheduler(dockRegistry, liveFid);
        dockRouter = new DockItemRouter(liveFid);
        dockRouter.setHandlers(p2pHandler, squareHandler, teamHandler, roomHandler);
        inboundGuard = new InboundGuard(liveFid, messagesDb);
        dockRouter.setInboundGuard(inboundGuard);
        startGames();
        int pruned = inboundGuard.prune();
        if (pruned > 0) TimberLogger.d(TAG, "Forgot %d replay records past retention", pruned);

        // Wire dock availability checker so group handlers verify target dock
        // connectivity before sending (prevents sending when fetch would fail)
        BaseHandler.DockAvailabilityChecker dockChecker = dockUrl -> {
            if (dockUrl == null) return false;
            if (dockRegistry.isFailed(dockUrl)) return false;
            return dockRegistry.getClientForDock(dockUrl) != null;
        };
        squareHandler.setDockAvailabilityChecker(dockChecker);
        teamHandler.setDockAvailabilityChecker(dockChecker);
        roomHandler.setDockAvailabilityChecker(dockChecker);

        p2pHandler.setDockRegistry(dockRegistry);
        squareHandler.setDockRegistry(dockRegistry);
        teamHandler.setDockRegistry(dockRegistry);
        roomHandler.setDockRegistry(dockRegistry);
        
        LocalDB<DockItem> unknownItemsDb = dbManager.getEntityDatabase(liveFid, DockItem.class, DockItem.class);
        dockRouter.setUnknownItemsDb(unknownItemsDb);
        
        dockScheduler.setCallback(new DockFetchScheduler.FetchCallback() {
            @Override
            public boolean onItemsFetched(List<DockItem> items, String dockUrl) {
                int count = dockRouter.routeItems(items, dockUrl);
                if (count > 0) {
                    TimberLogger.d(TAG, "Routed %d/%d dock items from %s", count, items.size(), dockUrl);
                }
                return !dockRouter.isClosed();
            }

            @Override
            public void onFetchSucceeded(String dockUrl) {
                // A collect that got through means the network is up: a good moment to retry
                // shared history whose download failed earlier.
                retryReceivedHistorySharesSoon();
                for (ImListener l : listeners) l.onDockReachability(dockUrl, true);
            }

            @Override
            public void onFetchError(String dockUrl, String error) {
                TimberLogger.w(TAG, "Dock fetch error from %s: %s", dockUrl, error);
                for (ImListener l : listeners) l.onDockReachability(dockUrl, false);
            }
        });
        
        initialized = true;
    }
    
    /**
     * Start the messaging service (after FUDP/FAPI are ready).
     */
    public void start(FudpNode fudpNode, FapiClient fapiClient) {
        retireOtherLiveManager();
        this.fudpNode = fudpNode;
        if (mapPresence == null && fudpNode != null) {
            mapPresence = new MapPresence(fudpNode, () -> this.fapiClient);
        }
        this.fapiClient = fapiClient;
        applyMapPresence();

        // Give the registry a long-lived FUDP node so it can always re-bootstrap a
        // dock connection that died (e.g. during a long sleep), even after every
        // per-dock client has been invalidated.
        if (dockRegistry != null) {
            dockRegistry.setRecoveryNode(fudpNode);
            dockRegistry.setBaseClient(() -> this.fapiClient);
        }
        
        // Whitelist liveFid itself so the user's own messages are never treated as stranger.
        if (contactPolicy != null && liveFid != null) {
            contactPolicy.addToWhitelist(liveFid);
            TimberLogger.d(TAG, "Whitelisted liveFid: %s", liveFid);
        }
        
        // Whitelist the FAPI server dealer so it never triggers stranger notifications.
        // The dealer only relays API responses; it does not send P2P messages.
        if (fapiClient != null && contactPolicy != null) {
            String dealerFid = fapiClient.getServicePeerId();
            if (dealerFid != null) {
                contactPolicy.addToWhitelist(dealerFid);
                TimberLogger.d(TAG, "Whitelisted FAPI server dealer: %s", dealerFid);
            }
        }
        
        // Initialize handlers with network components
        p2pHandler.initialize(fudpNode, fapiClient, symkeyStore);
        squareHandler.initialize(fudpNode, fapiClient, symkeyStore);
        teamHandler.initialize(fudpNode, fapiClient, symkeyStore);
        roomHandler.initialize(fudpNode, fapiClient, symkeyStore);
        
        if (pendingIssueManager != null) {
            pendingIssueManager.setFudpNode(fudpNode);
        }
        
        // Start message queue
        messageQueue.start();
        
        // Check for messages first, then rebuild the DOCK registry from the chain.
        executor.execute(() -> {
            try {
                // The scheduler starts on the DOCKs remembered from the last session, my own
                // first, so new messages do not wait for the chain lookups below. Right after
                // the bootstrap the FUDP connections are fresh, too.
                applyDockIntervals();
                dockScheduler.start();
                dockScheduler.fetchNow();
                com.fc.freer.utils.StartupTrace.mark("DOCK scheduler started on remembered DOCKs (own: %s)",
                        dockScheduler.getOwnDockUrl());

                // My own DOCK, where 1:1 messages, calls and invitations land. On a first
                // login nothing is remembered yet and this is what makes it known.
                dockRegistry.registerSelfDock(fapiClient);
                String ownDock = dockScheduler.getOwnDockUrl();
                com.fc.freer.utils.StartupTrace.mark("own DOCK registered: %s", ownDock);
                if (ownDock == null) {
                    com.fc.freer.utils.StartupSync.release("no own DOCK");
                } else {
                    dockScheduler.fetchNow();
                }

                // Refresh teams and groups updated since last known height
                Setting setting = SettingManager.getInstance().getCurrentSetting();
                if (setting != null && fapiClient != null) {
                    long teamH = setting.getLastTeamUpdateHeight();
                    long newTeamH = teamHandler.refreshUpdatedTeams(fapiClient, liveFid, teamH);
                    if (newTeamH > teamH) setting.setLastTeamUpdateHeight(newTeamH);

                    long groupH = setting.getLastGroupUpdateHeight();
                    long newGroupH = squareHandler.refreshUpdatedSquares(fapiClient, liveFid, groupH);
                    if (newGroupH > groupH) setting.setLastGroupUpdateHeight(newGroupH);
                }
                com.fc.freer.utils.StartupTrace.mark("teams and squares refreshed from the chain");

                dockRegistry.refreshAll(
                        getAllTalkPartners(),
                        roomHandler.getAllRooms(),
                        teamHandler.getAllTeams(),
                        squareHandler.getAllSquares(),
                        fapiClient
                );
                routeKeptGameItems();
                // Only after a full refresh: one cut short would drop recipients still
                // in use, and fetching them again later would start them from scratch.
                dockScheduler.setRegistryComplete();
                // Any DOCK learned only now is fetched at once.
                dockScheduler.fetchNow();
                com.fc.freer.utils.StartupTrace.mark("DOCK registry rebuilt: %d entries on %d DOCKs",
                        dockRegistry.size(), dockRegistry.getAllDockUrls().size());
                TimberLogger.i(TAG, "DOCK registry rebuilt with %d entries", dockRegistry.size());

                // Resume a pending registration (suppresses the dialog + resumes
                // polling) before the first check so a restart mid-confirmation
                // doesn't re-pop the setup prompt.
                restorePendingRegistration();
                checkChannelConfigured();

                // Answers received before the app last closed and not yet imported.
                retryReceivedHistorySharesSoon();
            } catch (Exception e) {
                TimberLogger.e(TAG, "Failed to start DOCK scheduler: %s", e.getMessage());
            }
        });
        
        // Set up FUDP event listener
        if (fudpNode != null) {
            fudpNode.setEventListener(new com.fc.fc_ajdk.fudp.node.NodeEventListener() {
                @Override
                public void onPeerConnected(String peerId, long connectionId) {
                    TimberLogger.d(TAG, "Peer connected: %s (conn=%d)", peerId, connectionId);
                    p2pHandler.updatePeerBook(peerId, null, null,
                            com.fc.fc_ajdk.data.fcData.DeliveryMethod.FUDP_DIRECT);
                    notifyPresenceChanged(peerId, true);
                }

                @Override
                public void onPeerDisconnected(String peerId, long connectionId) {
                    TimberLogger.d(TAG, "Peer disconnected: %s (conn=%d)", peerId, connectionId);
                    notifyPresenceChanged(peerId, false);
                }

                @Override
                public void onNotifyReceived(String peerId, long messageId, int dataType, byte[] data) {
                    TimberLogger.d(TAG, "FUDP NOTIFY received from %s: msgId=%d, dataType=%d", peerId, messageId, dataType);
                    p2pHandler.updatePeerBook(peerId, null, null,
                            com.fc.fc_ajdk.data.fcData.DeliveryMethod.FUDP_DIRECT);
                    notifyPresenceChanged(peerId, true);
                    // Stranger confirmation is now driven by the unified receive gate
                    // (onMessageReceived), so it behaves identically across FUDP/ROAD/DOCK.
                    handleIncomingBytes(data, peerId, messageId);
                }

                @Override
                public void onNotifyAck(String peerId, long messageId, long rttMs) {
                    TimberLogger.d(TAG, "FUDP NOTIFY_ACK from %s: msgId=%d, rtt=%dms", peerId, messageId, rttMs);
                    p2pHandler.updatePeerBook(peerId, null, null,
                            com.fc.fc_ajdk.data.fcData.DeliveryMethod.FUDP_DIRECT);
                    notifyPresenceChanged(peerId, true);
                    p2pHandler.handleNotifyAck(peerId, messageId, rttMs);
                }
                
                @Override
                public void onPingComplete(String peerId, long rttMs) {
                    TimberLogger.d(TAG, "Ping complete from %s: rtt=%dms", peerId, rttMs);
                    p2pHandler.updatePeerBook(peerId, null, null,
                            com.fc.fc_ajdk.data.fcData.DeliveryMethod.FUDP_DIRECT);
                    notifyPresenceChanged(peerId, true);
                }
            });
        }
        
        TimberLogger.i(TAG, "ImManager started for %s", liveFid);
    }

    private void checkChannelConfigured() {
        if (fapiClient == null) return;
        try {
            com.fc.fc_ajdk.data.fchData.Freer freer = fapiClient.getFreer(liveFid);
            if (freer == null) return;

            Map<String, String> home = freer.getHome();
            boolean hasDock = false;
            if (home != null) {
                for (Map.Entry<String, String> e : home.entrySet()) {
                    String key = e.getKey();
                    String val = e.getValue();
                    if (key == null || val == null || val.isEmpty()) continue;
                    if (key.startsWith("DOCK")) { hasDock = true; break; }
                }
            }

            channelConfigured = hasDock;

            if (hasDock) {
                // DOCK is live on-chain. If we were waiting on a registration TX,
                // the registration has confirmed: clear pending and let IM enable.
                if (registrationPending) {
                    clearPendingRegistration();
                    TimberLogger.i(TAG, "DOCK registration confirmed on-chain for %s", liveFid);
                    mainHandler.post(this::notifyChannelReady);
                }
                return;
            }

            // Not configured. Suppress the setup prompt while a registration TX is
            // still pending confirmation; the poll loop will keep re-checking.
            if (registrationPending) return;

            // Default the DOCK server to the current FAPI client's service ID (SID).
            String suggestedSid = (fapiClient.getApiAccount() != null)
                    ? fapiClient.getApiAccount().getProviderId() : null;
            final String finalSid = suggestedSid;
            mainHandler.post(() -> {
                if (channelSetupCallback != null) {
                    channelSetupCallback.onChannelNotConfigured(finalSid);
                }
                for (ImListener l : listeners) l.onChannelNotConfigured(finalSid);
            });
            TimberLogger.i(TAG, "No DOCK channel configured for %s, suggesting SID: %s", liveFid, suggestedSid);
        } catch (Exception e) {
            TimberLogger.w(TAG, "Failed to check channel configuration: %s", e.getMessage());
        }
    }

    /**
     * Returns whether the user has registered home.DOCK or home.FUDP on-chain.
     * Without one of these, P2P chat cannot operate.
     */
    public boolean isChannelConfigured() {
        return channelConfigured;
    }

    /** Whether the user dismissed the channel-setup prompt; UI should keep P2P disabled. */
    public boolean isChannelSetupDismissed() {
        return channelSetupDismissed;
    }

    public void setChannelSetupDismissed(boolean dismissed) {
        this.channelSetupDismissed = dismissed;
    }

    /**
     * Whether a home.DOCK registration TX has been broadcast but not yet
     * confirmed on-chain. While true, the channel-setup dialog must stay
     * suppressed even though {@link #isChannelConfigured()} is still false.
     */
    public boolean isRegistrationPending() {
        return registrationPending;
    }

    /**
     * Called when a HOME-register TX carrying home.DOCK has been broadcast.
     * Enters the "registration pending" state: IM stays disabled (DOCK is not
     * on-chain until the TX confirms), the setup dialog is suppressed, and a
     * poll loop refreshes the Freer until DOCK appears or the window expires.
     */
    public void onRegistrationTxSent(String txId) {
        persistPendingRegistration(txId, System.currentTimeMillis());
        registrationPending = true;
        TimberLogger.i(TAG, "DOCK registration TX %s broadcast for %s; entering pending state", txId, liveFid);
        startDockPoll();
    }

    private SharedPreferences dockRegPrefs() {
        return context.getSharedPreferences(DOCK_REG_PREFS, Context.MODE_PRIVATE);
    }

    private void persistPendingRegistration(String txId, long sentAt) {
        if (liveFid == null) return;
        dockRegPrefs().edit()
                .putString(KEY_DOCK_REG_TXID + liveFid, txId)
                .putLong(KEY_DOCK_REG_SENT_AT + liveFid, sentAt)
                .apply();
    }

    private void clearPendingRegistration() {
        registrationPending = false;
        if (dockPollRunnable != null) {
            mainHandler.removeCallbacks(dockPollRunnable);
        }
        if (liveFid == null) return;
        dockRegPrefs().edit()
                .remove(KEY_DOCK_REG_TXID + liveFid)
                .remove(KEY_DOCK_REG_SENT_AT + liveFid)
                .apply();
    }

    private long pendingRegistrationSentAt() {
        if (liveFid == null) return 0L;
        return dockRegPrefs().getLong(KEY_DOCK_REG_SENT_AT + liveFid, 0L);
    }

    /**
     * On startup, resume a pending DOCK registration that hasn't expired so a
     * restart during the confirmation window doesn't re-pop the setup dialog.
     * Expired records are cleared. Runs on the executor (callers hold it).
     */
    private void restorePendingRegistration() {
        long sentAt = pendingRegistrationSentAt();
        if (sentAt <= 0L) {
            registrationPending = false;
            return;
        }
        if (System.currentTimeMillis() - sentAt >= DOCK_REG_EXPIRY_MS) {
            TimberLogger.i(TAG, "Persisted DOCK registration for %s expired; clearing", liveFid);
            clearPendingRegistration();
            return;
        }
        registrationPending = true;
        TimberLogger.i(TAG, "Resuming pending DOCK registration for %s", liveFid);
        startDockPoll();
    }

    /** (Re)start the single poll loop that re-checks the on-chain DOCK state. */
    private void startDockPoll() {
        mainHandler.post(() -> {
            if (dockPollRunnable != null) {
                mainHandler.removeCallbacks(dockPollRunnable);
            }
            dockPollRunnable = () -> {
                if (!registrationPending) return;
                long sentAt = pendingRegistrationSentAt();
                if (sentAt <= 0L || System.currentTimeMillis() - sentAt >= DOCK_REG_EXPIRY_MS) {
                    TimberLogger.i(TAG, "DOCK registration poll for %s expired without confirmation", liveFid);
                    clearPendingRegistration();
                    // Re-check normally so the setup dialog can return if still unconfigured.
                    executor.execute(this::checkChannelConfigured);
                    return;
                }
                executor.execute(() -> {
                    checkChannelConfigured();
                    if (registrationPending) {
                        mainHandler.postDelayed(dockPollRunnable, DOCK_POLL_INTERVAL_MS);
                    }
                });
            };
            mainHandler.postDelayed(dockPollRunnable, DOCK_POLL_INTERVAL_MS);
        });
    }

    private void notifyChannelReady() {
        for (ImListener l : listeners) l.onChannelConfigured();
    }

    public boolean isReady() {
        return initialized && messagesDb != null && conversationsDb != null && talkPartnersDb != null;
    }

    /** Whether a FapiClient is currently attached to the handlers. */
    public boolean hasFapiClient() {
        return fapiClient != null;
    }

    /**
     * Re-attach a FapiClient to all handlers when the current one is missing.
     * <p>
     * An ImManager can be built (via {@link #start}) before the FAPI client has
     * finished (re)connecting — e.g. right after {@code ApiCenter.initiate()} on
     * waking from a long sleep or a process restore, when
     * {@code ApiCenter.getClient()} still returns null. Because {@link #isReady()}
     * does not depend on the FAPI client, that half-built manager is cached and
     * every send fails with "FAPI client not available" until the app is killed
     * and relaunched. Calling this once a client is available heals the manager
     * in place so it never gets stuck in that state.
     *
     * @return true if a FapiClient is now attached
     */
    public synchronized boolean ensureFapiClient(FapiClient client) {
        if (fapiClient != null) return true;
        if (client == null) return false;

        this.fapiClient = client;

        // Whitelist the FAPI server dealer so it never triggers stranger notifications.
        if (contactPolicy != null) {
            String dealerFid = client.getServicePeerId();
            if (dealerFid != null) {
                contactPolicy.addToWhitelist(dealerFid);
            }
        }

        // Re-initialize handlers with the now-available client.
        p2pHandler.initialize(fudpNode, client, symkeyStore);
        squareHandler.initialize(fudpNode, client, symkeyStore);
        teamHandler.initialize(fudpNode, client, symkeyStore);
        roomHandler.initialize(fudpNode, client, symkeyStore);

        TimberLogger.i(TAG, "Re-attached FapiClient to handlers for %s", liveFid);

        // Populate the DOCK registry now that resolution is possible (no-op if empty).
        refreshDockRegistry();
        refreshMapPresence();

        return true;
    }

    /** The one ImManager running in this process; null when none is. */
    private static ImManager live;

    /**
     * Only one ImManager may run at a time. One is made wherever a Setting is asked for it
     * (home, an IM screen, the top-up dialog), and reopening the vault loads a fresh Setting,
     * so the last session's manager can be left unknown to everyone and still running. Its
     * DOCK scheduler then polls with the old, closed FUDP connection, fails each time, and
     * marks the Talk, Square and Team tiles failed until the new scheduler's next fetch
     * clears them, over and over. Stop it here, whoever made it.
     */
    private void retireOtherLiveManager() {
        ImManager previous;
        synchronized (ImManager.class) {
            previous = live;
            live = this;
        }
        if (previous == null || previous == this) return;
        TimberLogger.i(TAG, "Stopping an earlier ImManager still running for %s", previous.liveFid);
        try {
            previous.stop();
        } catch (Exception e) {
            TimberLogger.w(TAG, "Error stopping the earlier ImManager: %s", e.getMessage());
        }
    }

    /**
     * Stop the messaging service.
     */
    public void stop() {
        synchronized (ImManager.class) {
            if (live == this) live = null;
        }
        if (dockScheduler != null) {
            dockScheduler.stop();
        }
        // Before the listeners go: a message taken in must still reach its chat.
        if (dockRouter != null) dockRouter.close();
        if (messageQueue != null) messageQueue.stop();
        if (callTicker != null) callTicker.shutdownNow();
        if (mapPresence != null) mapPresence.stop();
        mapPresence = null;
        if (symkeyStore != null) symkeyStore.clearCache();
        if (p2pHandler != null) p2pHandler.setMessageListener(null);
        if (squareHandler != null) squareHandler.setMessageListener(null);
        if (teamHandler != null) teamHandler.setMessageListener(null);
        if (roomHandler != null) roomHandler.setMessageListener(null);
        
        TimberLogger.i(TAG, "ImManager stopped for %s", liveFid);
    }
    
    // ========== Listener Management ==========

    /**
     * Add a listener. Multiple listeners can be registered simultaneously.
     */
    public void addListener(ImListener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    /**
     * Remove a previously registered listener.
     */
    public void removeListener(ImListener listener) {
        listeners.remove(listener);
    }

    /**
     * Convenience: clear all listeners and set a single one (backward compat).
     */
    public void setListener(ImListener listener) {
        listeners.clear();
        if (listener != null) {
            listeners.add(listener);
        }
    }
    
    public void setStrangerPeerCallback(StrangerPeerCallback callback) {
        this.strangerPeerCallback = callback;
    }

    public void setChannelSetupCallback(ChannelSetupCallback callback) {
        this.channelSetupCallback = callback;
    }
    
    public PendingIssueManager getPendingIssueManager() {
        return pendingIssueManager;
    }

    public void setPendingIssueManager(PendingIssueManager pim) {
        this.pendingIssueManager = pim;
        if (pim != null) {
            pim.setContactPolicy(this.contactPolicy);
            pim.setImManager(this);
            if (this.fudpNode != null) {
                pim.setFudpNode(this.fudpNode);
            }
        }
        // The team handler raises consensus-change issues as it stores freshly-synced teams.
        if (teamHandler != null) {
            teamHandler.setPendingIssueManager(pim);
        }
    }
    
    // ========== Send Messages ==========
    
    /**
     * Send a text message.
     */
    public void sendText(ImType type, String targetId, String text) {
        ImMessage message = ImMessage.createText(type, liveFid, targetId, text);
        send(message);
    }
    
    /**
     * Send a message.
     * Assigns a globally unique ID from the FUDP layer if not already set.
     */
    public void send(ImMessage message) {
        if (message == null) return;
        
        if (!message.hasFudpId() && fudpNode != null) {
            message.setIdFromLong(fudpNode.generateMessageId());
        }
        message.setSenderId(liveFid);
        
        boolean isReceipt = message.getContentType() == ContentType.RECEIPT;

        if (!isReceipt && !isRoomControlType(message.getContentType())
                && !isTeamNotification(message) && !isMeetingControl(message) && !isGameControl(message)) {
            messagesDb.put(message.getId(), message);
            addToConversationIndex(message);
            updateConversation(message);
            // Ours, so there is nothing for us to confirm.
            AnnouncementCenter.note(liveFid, message, true);

            // Initiating a P2P conversation is implicit acceptance of the peer:
            // whitelist them so their replies are delivered without a separate
            // stranger-confirmation prompt on our side. An explicit block wins,
            // so a blacklisted peer is not silently re-accepted by messaging them.
            if (message.getType() == ImType.P2P) {
                String peer = message.getTargetId();
                if (peer != null && contactPolicy != null
                        && !contactPolicy.isBlacklisted(peer)
                        && !contactPolicy.isWhitelisted(peer)) {
                    contactPolicy.addToWhitelist(peer);
                    TimberLogger.d(TAG, "Whitelisted P2P peer on outgoing message: %s", peer);
                }
            }
        }

        messageQueue.enqueue(message);
    }
    
    /**
     * Forward {@code sources} (oldest first) to one thread, each as a new message of its
     * own type from the live identity, then {@code comment} as a text after them when given.
     * See {@link com.fc.fc_ajdk.data.fcData.MessageForward}.
     *
     * @return how many messages were queued
     */
    public int forward(List<ImMessage> sources, ImType type, String targetId, String comment) {
        if (type == null || targetId == null || targetId.isEmpty()) return 0;
        List<ImMessage> copies = com.fc.fc_ajdk.data.fcData.MessageForward.copiesFor(
                sources, type, liveFid, targetId, System.currentTimeMillis());
        if (comment != null && !comment.trim().isEmpty()) {
            ImMessage note = ImMessage.createText(type, liveFid, targetId, comment.trim());
            long last = copies.isEmpty() ? System.currentTimeMillis() : copies.get(copies.size() - 1).getTimestamp();
            note.setTimestamp(last + 1);
            copies.add(note);
        }
        for (ImMessage copy : copies) send(copy);
        return copies.size();
    }

    /**
     * Retry a failed message.
     */
    public void retryMessage(String messageId) {
        messageQueue.retryNow(messageId);
    }

    /**
     * "Delete for me": the row leaves its thread for good on this device. Others keep theirs.
     *
     * <p>A blank stub stays under the id, marked deleted, because a stored id is what turns
     * away a re-delivery (a DOCK cursor reset, a history import, our own group echo); without
     * it the message would come back. The stub has no words, data or earlier versions. One of
     * ours still waiting to go out is taken off the queue: nobody has it yet.
     */
    public void deleteLocally(ImMessage message) {
        if (message == null || message.getId() == null) return;
        String id = message.getId();
        if (message.isOutgoing(liveFid) && message.getStatus() == MessageStatus.PENDING) {
            messageQueue.cancel(id);
        }
        executor.execute(() -> {
            ImMessage stored = messagesDb.get(id);
            if (stored != null) {
                stored.setDeleted(true);
                stored.setContent(null);
                stored.setData(null);
                stored.setBody(null);
                stored.setEditHistory(null);
                messagesDb.put(id, stored);
            }
            removeFromConversationIndex(message, id);
        });
    }

    private boolean isLocallyDeleted(String id) {
        ImMessage stored = id != null ? messagesDb.get(id) : null;
        return stored != null && Boolean.TRUE.equals(stored.getDeleted());
    }

    private void removeFromConversationIndex(ImMessage message, String id) {
        String partner = message.getType() == ImType.P2P
                ? message.getConversationPartnerId(liveFid) : message.getTargetId();
        String key = conversationIndexKey(message.getType(), partner);
        if (!messagesDb.getListNames().contains(key)) return;
        List<String> index = messagesDb.getAllFromList(key);
        if (index == null) return;
        int at = index.lastIndexOf(id);
        if (at >= 0) messagesDb.removeFromList(key, at);
    }

    /**
     * Forget one of ours that never went out: off the queue, out of the store and out of its
     * thread's index, so it stays gone when the chat is opened again. Nobody received it, so
     * there is nothing to withdraw. Anything that is not our own failed message is left alone.
     */
    public void discardUnsent(ImMessage message) {
        if (message == null || message.getId() == null || !message.isOutgoing(liveFid)
                || message.getStatus() != MessageStatus.FAILED) return;
        String id = message.getId();
        messageQueue.cancel(id);
        executor.execute(() -> {
            messagesDb.remove(id);
            removeFromConversationIndex(message, id);
        });
    }

    // ========== First-FCH Board ==========

    /** Result of posting a first-FCH request to the public nobody board. */
    public interface BoardSendCallback {
        void onResult(boolean success);
    }

    /**
     * Post a first-FCH request to the well-known public nobody board via a
     * direct DOCK put.
     *
     * Unlike {@link #send}, this deliberately creates no conversation and no
     * message-list entry — the board must never appear in the chat list — and
     * it reports the DOCK-put result rather than a delivery ack (a nobody board
     * has no owner to acknowledge). The callback runs on the main thread.
     */
    public void sendFirstFchBoardRequest(String note, BoardSendCallback callback) {
        executor.execute(() -> {
            boolean ok = false;
            try {
                String content = NobodyBoard.buildFirstFchRequest(liveFid, note);
                ImMessage request = ImMessage.createText(
                        ImType.P2P, liveFid, NobodyBoard.DEFAULT_NOBODY_FID, content);
                if (!request.hasFudpId() && fudpNode != null) {
                    request.setIdFromLong(fudpNode.generateMessageId());
                }
                MessageQueue.SendResult result = p2pHandler.send(request);
                ok = result == MessageQueue.SendResult.SUCCESS;
                if (!ok) {
                    TimberLogger.w(TAG, "First-FCH board request failed: %s", result);
                }
            } catch (Exception e) {
                TimberLogger.e(TAG, "Error posting first-FCH board request: %s", e.getMessage());
            }
            final boolean success = ok;
            if (callback != null) {
                mainHandler.post(() -> callback.onResult(success));
            }
        });
    }

    // ========== Team Notification ==========

    public static final String TEAM_INVITE_PREFIX = "[TEAM_INVITE]";
    public static final String TEAM_TRANSFER_PREFIX = "[TEAM_TRANSFER]";

    /** Send an informational P2P message notifying the recipient they have been invited. */
    public void sendTeamInviteNotification(String targetFid, String teamId, String teamName) {
        if (targetFid == null || teamId == null) return;
        String name = (teamName != null && !teamName.isEmpty()) ? teamName : teamId;
        sendText(ImType.P2P, targetFid, TEAM_INVITE_PREFIX + teamId + "|" + name);
        TimberLogger.i(TAG, "Sent team invite notification to %s: team=%s", targetFid, teamId);
    }

    /** Send an informational P2P message notifying the recipient that a team is being transferred to them. */
    public void sendTeamTransferNotification(String targetFid, String teamId, String teamName) {
        if (targetFid == null || teamId == null) return;
        String name = (teamName != null && !teamName.isEmpty()) ? teamName : teamId;
        sendText(ImType.P2P, targetFid, TEAM_TRANSFER_PREFIX + teamId + "|" + name);
        TimberLogger.i(TAG, "Sent team transfer notification to %s: team=%s", targetFid, teamId);
    }
    
    // ========== Symkey Request / Response ==========

    /**
     * Handle incoming SYMKEY-related messages (requests and pushes).
     * @return true if the message was handled and should not be processed further
     */
    private boolean handleSymkeyMessage(ImMessage message) {
        if (message == null) return false;

        ContentType ct = message.getContentType();

        // SYMKEY_HISTORY is an accepted alias, never sent. Its content is the
        // batch form of a SYMKEY request, which one parser now reads, so it
        // takes the same path rather than a second one that could drift.
        if (ct == ContentType.REQUEST
                && (message.getRequestType() == RequestType.SYMKEY
                    || message.getRequestType() == RequestType.SYMKEY_HISTORY)) {
            TimberLogger.i(TAG, "Received symkey request from %s: %s",
                    message.getSenderId(), message.getContent());
            boolean handled = false;
            if (teamHandler != null) {
                handled = teamHandler.handleSymkeyRequest(message);
            }
            if (!handled && roomHandler != null) {
                handled = roomHandler.handleSymkeyRequest(message);
            }
            if (!handled) {
                TimberLogger.d(TAG, "Symkey request not handled (not a member, or none of the versions held)");
            }
            return true;
        }

        if (ct == ContentType.REQUEST && message.getRequestType() == RequestType.ROOM_INFO) {
            TimberLogger.i(TAG, "Received room info request from %s: %s", message.getSenderId(), message.getContent());
            boolean handled = false;
            if (roomHandler != null) {
                handled = roomHandler.handleRoomInfoRequest(message);
            }
            if (!handled) {
                TimberLogger.d(TAG, "Room info request not handled (not a member or no room)");
            }
            return true;
        }

        if (ct == ContentType.SYMKEY) {
            handleSymkeyDelivery(message);
            return true;
        }

        return false;
    }

    /**
     * A symkey has arrived. Decide whether it may be stored, store it, and record both -- §4.2.
     */
    private void handleSymkeyDelivery(ImMessage message) {
        String requestId = message.getRequestId();
        String senderFid = message.getSenderId();

        String entityId = null;
        String content = message.getContent();
        if (content != null) {
            int colonIdx = content.indexOf(':');
            entityId = colonIdx > 0 ? content.substring(0, colonIdx) : content;
        }
        long version = message.getSymkeyVersion() != null ? message.getSymkeyVersion() : 1L;

        if (!mayAcceptKey(entityId, version, senderFid, requestId)) {
            TimberLogger.d(TAG, "Dropping unsolicited symkey for %s from %s", entityId, senderFid);
            if (keyLedger != null && entityId != null && senderFid != null) {
                keyLedger.recordReceived(entityId, version, senderFid,
                        KeyLedger.Outcome.REFUSED, false, requestId);
            }
            return;
        }

        TimberLogger.i(TAG, "Received symkey for %s from %s (requestId=%s)", entityId, senderFid, requestId);

        SymkeyStore.StoreResult stored = null;
        if (teamHandler != null) {
            stored = teamHandler.handleSymkeyShare(message);
        }
        if (stored == null && roomHandler != null) {
            stored = roomHandler.handleSymkeyShare(message);
        }
        if (stored == null) return;

        if (keyLedger != null && entityId != null && senderFid != null) {
            keyLedger.recordReceived(entityId, version, senderFid,
                    KeyLedger.outcomeOf(stored), requestId != null, requestId);
        }

        boolean held = stored == SymkeyStore.StoreResult.STORED
                || stored == SymkeyStore.StoreResult.DUPLICATE;
        if (!held || entityId == null) return;

        // Resolved on the key being *stored*, not on it arriving: a cipher that
        // would not open left us no better off, and an ask cleared then would
        // stop us asking anybody else.
        if (keyAskStore != null) keyAskStore.resolve(entityId, version);

        String finalEntityId = entityId;
        redecryptPendingMessages(finalEntityId);
        retryHeldGames(finalEntityId);
        long currentVersion = symkeyStore != null ? symkeyStore.getCurrentVersion(finalEntityId) : 0L;
        mainHandler.post(() -> {
            for (ImListener l : listeners) l.onSymkeyReceived(finalEntityId, currentVersion);
        });
    }

    /**
     * Whether a delivered key may be stored -- FIMP4V3 §4.2 / FIMP2V3 §4.4, which nothing
     * implemented until now: any member could push arbitrary keys at any other.
     *
     * <p>Exactly three things admit a key:
     *
     * <ol>
     *   <li>the verified sender <b>owns</b> the entity;</li>
     *   <li>the verified sender is our <b>own FID</b> — one identity is signed in on several
     *       devices by design, and the envelope signature proves the sender holds this
     *       identity's prikey, so the key came from us whatever device sent it. It is also the
     *       only route a reinstalled owner has, since their other device may hold the only copy
     *       of the key in existence;</li>
     *   <li>it answers an ask this device still has a record of, <b>and</b> carries a version
     *       that ask named.</li>
     * </ol>
     *
     * <p>Solicitation is never inferred from the mere presence of a request id. This rule is
     * also what bounds the store now that nothing is overwritten: "the owner, ourselves, or what
     * we asked for" is what stops somebody else filling it.
     */
    private boolean mayAcceptKey(String entityId, long version, String senderFid, String requestId) {
        if (entityId == null || senderFid == null) return false;
        if (liveFid.equals(senderFid)) return true;
        if (isEntityOwner(entityId, senderFid)) return true;
        return keyAskStore != null && keyAskStore.isSolicited(requestId, entityId, version);
    }

    /**
     * Whether this FID owns the team or room, as the local copy of it records.
     *
     * <p>Both are asked, not the first that has a record: an id that names a room here and a
     * team there is not something this device can rule out, and stopping at the room would
     * refuse the team owner's own key.
     */
    private boolean isEntityOwner(String entityId, String fid) {
        if (entityId == null || fid == null) return false;
        if (roomHandler != null) {
            Room room = roomHandler.getRoom(entityId);
            if (room != null && room.isOwner(fid)) return true;
        }
        if (teamHandler != null) {
            Team team = teamHandler.getTeam(entityId);
            if (team != null && fid.equals(team.getOwner())) return true;
        }
        return false;
    }

    /**
     * Re-decrypt messages that previously failed decryption due to missing symkey.
     * Scans the conversation index for the entity, finds messages with cipher still present
     * and placeholder content, decrypts them with the now-available symkey, and updates the DB.
     */
    private void redecryptPendingMessages(String entityId) {
        if (entityId == null || symkeyStore == null || messagesDb == null) return;

        ImType entityType = entityTypeOf(entityId);
        if (entityType == null) return;

        String convKey = conversationIndexKey(entityType, entityId);
        List<String> index = messagesDb.getAllFromList(convKey);
        if (index == null || index.isEmpty()) return;

        List<ImMessage> redecrypted = new ArrayList<>();

        for (String msgId : index) {
            ImMessage msg = messagesDb.get(msgId);
            if (msg == null) continue;
            if (msg.getBody() == null) continue;
            if (msg.getContent() != null && !SealedRow.isPlaceholder(msg.getContent())) continue;

            Long version = msg.getSymkeyVersion();
            long wanted = version != null ? version : 1L;

            try {
                // Every key held at this version is tried; the body's AES-GCM
                // tag decides which one is the right one.
                for (byte[] symkey : symkeyStore.getSymkeys(entityId, wanted)) {
                    if (ImMessageBody.openWithSymkey(msg, symkey)) {
                        // The bundle is redundant once the plaintext is beside it.
                        msg.setBody(null);
                        applyPendingAmends(msg, false);
                        messagesDb.put(msg.getId(), msg);
                        redecrypted.add(msg);
                        // A sealed row says nothing until now, so an announcement in it is
                        // first seen here.
                        AnnouncementCenter.note(liveFid, msg, msg.isOutgoing(liveFid));
                        break;
                    }
                }
            } catch (Exception e) {
                TimberLogger.w(TAG, "Re-decrypt failed for message %s: %s", msgId, e.getMessage());
            }
        }

        redecryptSealedEdits(entityId, entityType);

        if (!redecrypted.isEmpty()) {
            TimberLogger.i(TAG, "Re-decrypted %d messages for entity %s", redecrypted.size(), entityId);
            mainHandler.post(() -> {
                for (ImListener l : listeners) l.onMessagesRedecrypted(entityId, redecrypted);
            });
        }
    }

    /** Whether this id names a team or a room on this device. */
    private ImType entityTypeOf(String entityId) {
        if (teamHandler != null && teamHandler.getTeam(entityId) != null) return ImType.TEAM;
        if (roomHandler != null && roomHandler.getRoom(entityId) != null) return ImType.ROOM;
        return null;
    }

    /**
     * The symkey versions this entity's stored messages need and this device
     * does not hold, ascending.
     *
     * <p>Read from the stored messages rather than from the current version,
     * because the versions that cannot be opened are characteristically
     * <em>older</em> than the one held. A member who joined after several
     * rotations has the newest key and none of the ones before it.
     */
    public List<Long> missingSymkeyVersions(String entityId) {
        List<Long> missing = new ArrayList<>();
        if (entityId == null || symkeyStore == null || messagesDb == null) return missing;

        ImType entityType = entityTypeOf(entityId);
        if (entityType == null) return missing;

        java.util.TreeSet<Long> wanted = new java.util.TreeSet<>();
        if (entityType == ImType.ROOM && heldGames != null) {
            for (ImMessage held : heldGames.held(com.fc.freer.game.GameBoard.chatKey(entityType, entityId),
                    System.currentTimeMillis())) {
                if (!SealedRow.isPlaceholder(held.getContent())) continue;
                long v = held.getSymkeyVersion() != null ? held.getSymkeyVersion() : 1L;
                if (!symkeyStore.hasSymkey(entityId, v)) wanted.add(v);
            }
        }

        List<String> index = messagesDb.getAllFromList(conversationIndexKey(entityType, entityId));
        if (index == null) index = List.of();
        for (String msgId : index) {
            ImMessage msg = messagesDb.get(msgId);
            if (msg == null || msg.getBody() == null) continue;
            if (msg.getContent() != null && !SealedRow.isPlaceholder(msg.getContent())) continue;
            Long version = msg.getSymkeyVersion();
            long v = version != null ? version : 1L;
            if (!symkeyStore.hasSymkey(entityId, v)) wanted.add(v);
        }
        missing.addAll(wanted);
        return missing;
    }

    /**
     * Ask the entity's owner for every symkey version its stored messages need
     * and this device lacks -- FIMP4V3 §7.4 / FIMP2V3 §7.4.
     *
     * <p>This is what recovers a conversation that was already sealed before
     * the key ever arrived. The per-message hook in the handlers only fires as
     * a message arrives; nothing revisited what was already on disk, so a
     * member missing an old version had no path back to it.
     */
    public void requestMissingSymkeys(String entityId) {
        if (entityId == null) return;
        executor.execute(() -> {
            List<Long> missing = missingSymkeyVersions(entityId);
            if (missing.isEmpty()) return;
            TimberLogger.i(TAG, "Entity %s is missing symkey versions %s; asking", entityId, missing);
            // One message naming them all, rather than one per version on the
            // owner's DOCK at our expense -- and a burst their cooldown would be
            // right to throttle.
            requestSymkeys(entityId, missing, null);
        });
    }

    /**
     * Ask for the symkey of {@code entityId}, from one person.
     *
     * @param version the version wanted, or null for whatever they hold now
     * @param fromFid who to ask, or null for the entity's owner
     */
    public void requestSymkey(String entityId, Long version, String fromFid) {
        List<Long> versions = version != null ? List.of(version) : List.of();
        requestSymkeys(entityId, versions, fromFid);
    }

    /** Ask the entity's owner for one version, or for whatever they hold now. */
    public void requestTeamSymkey(String entityId, Long version) {
        requestSymkey(entityId, version, null);
    }

    public void requestTeamSymkey(String entityId) {
        requestSymkey(entityId, null, null);
    }

    /**
     * Ask one person for symkey versions -- FIMP4V3 §5.1/§5.2, FIMP2V3 §5.2/§5.3, one request
     * whether it names zero versions, one, or many.
     *
     * @param versions the versions wanted; empty means "whatever you hold now"
     * @param fromFid  who to ask, or null for the entity's owner
     */
    public void requestSymkeys(String entityId, List<Long> versions, String fromFid) {
        if (entityId == null) return;
        executor.execute(() -> {
            List<Long> wanted = versions != null ? versions : List.<Long>of();

            String targetFid = fromFid;
            if (targetFid == null) {
                targetFid = ownerOf(entityId);
                if (targetFid == null) {
                    TimberLogger.w(TAG, "Cannot request symkey: entity %s or owner not found", entityId);
                    return;
                }
            }

            // "Already available" has to mean the versions asked for. Guarding
            // on "any key at all" is why a member holding v2..v6 and missing v1
            // never asked for anything: it held a key, so every request was
            // suppressed before it was built.
            if (symkeyStore != null) {
                if (wanted.isEmpty()) {
                    if (symkeyStore.hasSymkey(entityId)) {
                        TimberLogger.d(TAG, "Symkey already available for %s", entityId);
                        return;
                    }
                } else {
                    List<Long> stillMissing = new ArrayList<>();
                    for (Long v : wanted) {
                        if (v != null && !symkeyStore.hasSymkey(entityId, v)) stillMissing.add(v);
                    }
                    if (stillMissing.isEmpty()) {
                        TimberLogger.d(TAG, "Every asked symkey version already held for %s", entityId);
                        return;
                    }
                    wanted = stillMissing;
                }
            }

            // targetFid may be this very identity: a second device signed in as
            // the owner holds no symkey of its own, and the device that created
            // the entity is the only one that can hand it over. That request
            // travels the ordinary P2P route -- own DOCK, sealed to our own
            // pubkey -- and the other device answers it like any member's.
            // Skipping it here is what left a re-installed owner permanently
            // unable to read their own team.

            sendSymkeyRequest(entityId, wanted, targetFid, true);
        });
    }

    /**
     * Build, record and send one symkey request.
     *
     * <p><b>The ask is recorded before the answer can arrive</b>, on this path and every other,
     * because {@link #mayAcceptKey} reads that record: a request sent without one would go out,
     * be answered, and be dropped on arrival — permanently, and invisibly, since the owner's
     * answers would still get through.
     *
     * @param versions          the versions wanted; empty asks for whatever they hold now
     * @param reportUnreachable whether an unreachable responder is worth telling the user about;
     *                          false when this is one of several members being asked at once
     * @return true if the request was sent
     */
    private boolean sendSymkeyRequest(String entityId, List<Long> versions, String targetFid,
                                      boolean reportUnreachable) {
        // The cooldown is per person, not per question: what the limit bounds is cost borne by
        // whoever answers, so asking somebody else is not a repeat and costs the first member
        // nothing. A batch is several questions, so the versions this member was asked for
        // recently are dropped from it and the rest still go -- silencing the whole batch
        // because one of its versions was asked for a minute ago would throttle recovery
        // rather than traffic.
        // What the request will name -- at most the first 64, ascending -- and so all that may be
        // recorded: an ask filed under a version the content dropped would wait on an answer
        // that cannot come, and hold its cooldown for nothing.
        versions = SymkeyStore.wantedVersions(versions);
        List<Long> wanted = new ArrayList<>();
        if (keyAskStore == null) {
            wanted.addAll(versions);
        } else if (versions.isEmpty()) {
            if (keyAskStore.onCooldown(KeyAskStore.Kind.SYMKEY, entityId, KeyAskStore.CURRENT, targetFid)) {
                TimberLogger.d(TAG, "Symkey request for %s to %s on cooldown, skipping", entityId, targetFid);
                return false;
            }
        } else {
            for (Long v : versions) {
                if (v == null) continue;
                if (!keyAskStore.onCooldown(KeyAskStore.Kind.SYMKEY, entityId, v, targetFid)) wanted.add(v);
            }
            if (wanted.isEmpty()) {
                TimberLogger.d(TAG, "Every version of %s already asked of %s recently, skipping",
                        entityId, targetFid);
                return false;
            }
        }

        if (!hasReachableChannels(targetFid)) {
            TimberLogger.w(TAG, "%s has no reachable channels, skipping symkey request", targetFid);
            if (reportUnreachable) {
                String msg = context.getString(R.string.owner_no_reachable_channels);
                mainHandler.post(() -> {
                    for (ImListener l : listeners) l.onError(msg);
                });
            }
            return false;
        }

        String content = wanted.isEmpty()
                ? SymkeyStore.requestContent(entityId, (Long) null)
                : SymkeyStore.requestContent(entityId, wanted);
        if (content == null) return false;

        String nonce = generateSymkeyNonce();
        ImMessage request = ImMessage.createRequest(
                ImType.P2P, liveFid, targetFid, RequestType.SYMKEY, content);
        request.setRequestId(nonce);
        // The nonce is the message's id too. FIMP4V3 §5 has the answer echo the request's id,
        // which is what the Mac does, and the transport keeps an id already set -- so without
        // this, a Mac member's answer named a FUDP id we never recorded, and mayAcceptKey
        // dropped it whenever the Mac was not the owner.
        request.setId(nonce);

        // Recorded *before* the send, never after. A send that fails then costs a two-minute
        // wait, which is the cheap side of this trade: a record written after the send could
        // lose the race with the answer, and an answer arriving with no record is dropped
        // permanently, with nothing to tell either side why.
        //
        // Filed under each version named, and under "current" only when the request named
        // none. A batch filed under "current" as well would accept any version back under its
        // id -- which is the half of FIMP4V3 §4.2 that says the version delivered must be one
        // the ask named -- and one key arriving would clear the whole batch.
        if (keyAskStore != null) {
            if (wanted.isEmpty()) {
                keyAskStore.recordAsk(KeyAskStore.Kind.SYMKEY, entityId,
                        KeyAskStore.CURRENT, targetFid, nonce);
            } else {
                for (Long v : wanted) {
                    keyAskStore.recordAsk(KeyAskStore.Kind.SYMKEY, entityId, v, targetFid, nonce);
                }
            }
        }

        MessageQueue.SendResult result = p2pHandler.send(request);
        if (result != MessageQueue.SendResult.SUCCESS) {
            TimberLogger.w(TAG, "Failed to send symkey request for %s to %s: %s", entityId, targetFid, result);
            return false;
        }

        TimberLogger.i(TAG, "Sent symkey request for %s %s to %s (nonce=%s)",
                entityId, wanted.isEmpty() ? "(current)" : wanted, targetFid, nonce);
        return true;
    }

    /** The team or room owner, as the local copy records it. */
    private String ownerOf(String entityId) {
        if (teamHandler != null) {
            Team team = teamHandler.loadTeamInfo(entityId);
            if (team != null && team.getOwner() != null) return team.getOwner();
        }
        if (roomHandler != null) {
            Room room = roomHandler.getRoom(entityId);
            if (room != null) return room.getOwner();
        }
        return null;
    }

    private String generateSymkeyNonce() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    /**
     * Send symkey requests to specific members (for the manual "Ask Symkey" flow).
     * Works for both team and room entities.
     */
    public void requestSymkeyFromMembers(String entityId, List<String> targetFids) {
        requestSymkeyFromMembers(entityId, targetFids, null);
    }

    /**
     * Send symkey requests to specific members, naming a version.
     *
     * @param version the version wanted, or null for whatever the member holds now
     */
    public void requestSymkeyFromMembers(String entityId, List<String> targetFids, Long version) {
        if (entityId == null || targetFids == null || targetFids.isEmpty()) return;
        if (fapiClient == null) return;

        executor.execute(() -> {
            List<Long> versions = version != null ? List.of(version) : List.<Long>of();
            List<String> unreachable = new ArrayList<>();

            for (String targetFid : targetFids) {
                // Our own FID is a legitimate target: another device of this
                // identity may hold the key this one is missing.
                if (!hasReachableChannels(targetFid)) {
                    TimberLogger.w(TAG, "Member %s has no reachable channels, skipping", targetFid);
                    unreachable.add(targetFid);
                    continue;
                }
                sendSymkeyRequest(entityId, versions, targetFid, false);
            }

            if (!unreachable.isEmpty()) {
                String msg = context.getString(R.string.members_no_reachable_channels, unreachable.size());
                mainHandler.post(() -> {
                    for (ImListener l : listeners) l.onError(msg);
                });
            }
        });
    }

    /**
     * Handle incoming ROOM_INFO messages.
     * Delegates to RoomHandler to create/update the local Room and store symkey.
     * @return true if the message was a ROOM_INFO and was handled
     */
    private boolean handleRoomInfoMessage(ImMessage message) {
        if (message == null) return false;
        if (message.getContentType() != ContentType.ROOM_INFO) return false;

        String senderFid = message.getSenderId();
        TimberLogger.i(TAG, "Received ROOM_INFO from %s", senderFid);

        boolean isFromOwner = false;
        String roomId = null;
        if (message.getContent() != null) {
            try {
                com.fc.fc_ajdk.data.fcData.RoomInfo ri =
                        com.fc.fc_ajdk.data.fcData.RoomInfo.fromJson(message.getContent());
                if (ri != null) {
                    roomId = ri.getId();
                    // The owner on OUR record decides, never the owner the message claims: a
                    // member naming themselves owner used to pass here and take the room over.
                    // Only a room we do not hold yet (an invitation, which a person decides on)
                    // has nothing but the message's word to go by.
                    Room known = roomHandler != null && roomId != null ? roomHandler.getRoom(roomId) : null;
                    String owner = known != null ? known.getOwner() : ri.getOwner();
                    if (senderFid != null && senderFid.equals(owner)) isFromOwner = true;
                }
            } catch (Exception ignored) {}
        }

        // A room's details response carries a key too, so the same rule guards it -- §4.2 with
        // FIMP2V3's one room-specific difference: the thing being answered may be a ROOM_INFO
        // request rather than a SYMKEY one.
        String nonce = message.getRequestId();
        if (!isFromOwner && !liveFid.equals(senderFid)
                && !(keyAskStore != null && roomId != null
                     && keyAskStore.isSolicited(nonce, roomId, KeyAskStore.CURRENT))) {
            TimberLogger.d(TAG, "Ignoring ROOM_INFO from %s: neither owner nor an answer we asked for", senderFid);
            return true;
        }

        if (roomHandler != null) {
            boolean handled = roomHandler.handleRoomInfoShare(message);
            if (handled) {
                Room room = roomHandler.getRoom(message.getTargetId());
                if (room == null && message.getContent() != null) {
                    try {
                        com.fc.fc_ajdk.data.fcData.RoomInfo ri =
                                com.fc.fc_ajdk.data.fcData.RoomInfo.fromJson(message.getContent());
                        if (ri != null && ri.getId() != null) {
                            room = roomHandler.getRoom(ri.getId());
                        }
                    } catch (Exception ignored) {}
                }
                if (room != null) {
                    ensureRoomConversation(room);
                    String entityId = room.getId();
                    retryHeldGames(entityId);
                    long roomSymkeyVersion = symkeyStore != null ? symkeyStore.getCurrentVersion(entityId) : 0L;
                    mainHandler.post(() -> {
                        for (ImListener l : listeners) l.onRoomInfoReceived(entityId, roomSymkeyVersion);
                    });
                }
                refreshDockRegistry();
                mainHandler.post(() -> {
                    for (ImListener l : listeners) l.onMessageReceived(message);
                });
            } else if (isFromOwner && message.getContent() != null) {
                createRoomInvitePendingIssue(senderFid, message.getContent());
            }
        }
        return true;
    }

    /**
     * Handle incoming ROOM_LEAVE messages.
     * Delegates to RoomHandler so the owner can remove the member and broadcast updates.
     * @return true if the message was a ROOM_LEAVE and was handled
     */
    private boolean handleRoomLeaveMessage(ImMessage message) {
        if (message == null) return false;
        if (message.getContentType() != ContentType.ROOM_LEAVE) return false;

        String senderFid = message.getSenderId();
        TimberLogger.i(TAG, "Received ROOM_LEAVE from %s", senderFid);

        if (roomHandler != null) {
            boolean handled = roomHandler.handleRoomLeaveMessage(message);
            if (handled) {
                String roomId = message.getContent();
                Room room = roomHandler.getRoom(roomId);
                if (room != null) {
                    ensureRoomConversation(room);
                }
                if (senderFid != null) {
                    addRoomSystemMessage(roomId, context.getString(R.string.member_left_room, senderFid));
                }
                refreshDockRegistry();
            }
            return true;
        }
        return false;
    }

    /**
     * Handle incoming ROOM_ACCEPT messages.
     * Only the room owner acts on these: the pending member is marked confirmed.
     * @return true if the message was a ROOM_ACCEPT (always consumed)
     */
    private boolean handleRoomAcceptMessage(ImMessage message) {
        if (message == null) return false;
        if (message.getContentType() != ContentType.ROOM_ACCEPT) return false;

        String senderFid = message.getSenderId();
        TimberLogger.i(TAG, "Received ROOM_ACCEPT from %s", senderFid);

        if (roomHandler != null) {
            boolean confirmed = roomHandler.handleRoomAcceptMessage(message);
            if (confirmed) {
                String roomId = message.getContent();
                Room room = roomHandler.getRoom(roomId);
                if (room != null) {
                    ensureRoomConversation(room);
                }
                addRoomSystemMessage(roomId, context.getString(R.string.member_joined_room, senderFid));
            }
        }
        return true;
    }

    /**
     * Handle incoming ROOM_DISBAND messages (P2P or via the room channel).
     * Only valid from the room owner: deactivates the room locally and
     * marks the conversation as left.
     * @return true if the message was a ROOM_DISBAND (always consumed)
     */
    private boolean handleRoomDisbandMessage(ImMessage message) {
        if (message == null) return false;
        if (message.getContentType() != ContentType.ROOM_DISBAND) return false;

        String senderFid = message.getSenderId();
        TimberLogger.i(TAG, "Received ROOM_DISBAND from %s", senderFid);

        if (roomHandler != null) {
            boolean handled = roomHandler.handleRoomDisbandMessage(message);
            if (handled) {
                String roomId = message.getContent();
                addRoomSystemMessage(roomId, context.getString(R.string.room_disbanded_system));
                markRoomConversationAsLeft(roomId);
                refreshDockRegistry();
            }
        }
        return true;
    }

    /**
     * Handle incoming ROOM_REMOVED messages.
     * Only valid from the room owner: this user was removed from the room,
     * so it is deactivated locally and the conversation marked as left.
     * @return true if the message was a ROOM_REMOVED (always consumed)
     */
    private boolean handleRoomRemovedMessage(ImMessage message) {
        if (message == null) return false;
        if (message.getContentType() != ContentType.ROOM_REMOVED) return false;

        String senderFid = message.getSenderId();
        TimberLogger.i(TAG, "Received ROOM_REMOVED from %s", senderFid);

        if (roomHandler != null) {
            boolean handled = roomHandler.handleRoomRemovedMessage(message);
            if (handled) {
                String roomId = message.getContent();
                addRoomSystemMessage(roomId, context.getString(R.string.removed_from_room_system));
                markRoomConversationAsLeft(roomId);
                refreshDockRegistry();
            }
        }
        return true;
    }

    /**
     * Transport-only messages: never stored as chat messages or shown in conversation lists.
     * Includes all ROOM control signals plus ROOM_INFO and SYMKEY distribution messages.
     */
    /**
     * A MEETING_END, or a host's re-post of a rekeyed meeting's keys (VOICE_SPEC
     * §3.3): they change a meeting's card, and are no chat row of their own.
     */
    private static boolean isMeetingControl(ImMessage message) {
        if (message.getContentType() != ContentType.CALL
                || (message.getType() != ImType.TEAM && message.getType() != ImType.ROOM)) {
            return false;
        }
        com.fc.fc_ajdk.call.MeetingSignal s = com.fc.fc_ajdk.call.MeetingSignal.fromJson(message.getContent());
        return s != null && (s.op == com.fc.fc_ajdk.call.MeetingSignal.Op.MEETING_END || s.keyEpochOrZero() > 0);
    }

    private static boolean isRoomControlType(ContentType ct) {
        return ct == ContentType.ROOM_LEAVE || ct == ContentType.ROOM_ACCEPT
                || ct == ContentType.ROOM_DISBAND || ct == ContentType.ROOM_REMOVED
                || ct == ContentType.ROOM_INFO || ct == ContentType.SYMKEY;
    }

    /**
     * Team invite/transfer notifications sent as ephemeral TEXT messages.
     * They should not be stored on the sender side (the recipient stores them on receipt).
     */
    private static boolean isTeamNotification(ImMessage message) {
        if (message == null || message.getContentType() != ContentType.TEXT) return false;
        String content = message.getContent();
        return content != null
                && (content.startsWith(TEAM_INVITE_PREFIX) || content.startsWith(TEAM_TRANSFER_PREFIX));
    }

    /**
     * Mark a room conversation as left so it disappears from the active room list.
     */
    public void markRoomConversationAsLeft(String roomId) {
        if (roomId == null || conversationsDb == null) return;
        String convId = ImType.ROOM.name() + "_" + roomId;
        Conversation conv = conversationsDb.get(convId);
        if (conv != null) {
            conv.setLeftGroup(true);
            conversationsDb.put(convId, conv);
        }
    }

    private void addRoomSystemMessage(String roomId, String text) {
        if (roomId == null || text == null) return;

        ImMessage sysMsg = new ImMessage();
        sysMsg.setId(UUID.randomUUID().toString());
        sysMsg.setType(ImType.ROOM);
        sysMsg.setSenderId(null);
        sysMsg.setTargetId(roomId);
        sysMsg.setContentType(ContentType.TEXT);
        sysMsg.setContent(text);
        sysMsg.setTimestamp(System.currentTimeMillis());
        sysMsg.setStatus(MessageStatus.DELIVERED);

        messagesDb.put(sysMsg.getId(), sysMsg);
        addToConversationIndex(sysMsg);
        updateConversation(sysMsg);

        mainHandler.post(() -> {
            for (ImListener l : listeners) l.onMessageReceived(sysMsg);
        });
    }

    /**
     * Create a PendingIssue for a new room invitation.
     * Called when handleRoomInfoShare() returns false (room not in DB yet).
     */
    private void createRoomInvitePendingIssue(String senderFid, String roomInfoJson) {
        if (pendingIssueManager == null || roomInfoJson == null) return;

        try {
            com.fc.fc_ajdk.data.fcData.RoomInfo ri =
                    com.fc.fc_ajdk.data.fcData.RoomInfo.fromJson(roomInfoJson);
            if (ri == null || ri.getId() == null) return;

            String roomName = ri.getName() != null ? ri.getName() : ri.getId();
            boolean created = pendingIssueManager.addRoomInviteIssue(
                    senderFid, ri.getId(), roomName, roomInfoJson);

            if (created) {
                PendingIssue issue = PendingIssue.createRoomInvite(
                        senderFid, ri.getId(), roomName, roomInfoJson);
                mainHandler.post(() -> {
                    for (ImListener l : listeners) l.onRoomInviteReceived(issue);
                });
                TimberLogger.i(TAG, "Created room invite pending issue for room %s from %s",
                        ri.getId(), senderFid);
            }
        } catch (Exception e) {
            TimberLogger.w(TAG, "Failed to create room invite issue: %s", e.getMessage());
        }
    }

    /**
     * Handle an accepted room invite from PendingIssueManager.
     * Creates the room from the stored roomInfo JSON, stores symkey, and sets up conversation.
     */
    public void handleAcceptedRoomInvite(String roomInfoJson) {
        if (roomHandler == null || roomInfoJson == null) return;

        Room room = roomHandler.acceptRoomInvite(roomInfoJson);
        if (room != null) {
            ensureRoomConversation(room);
            refreshDockRegistry();
            String entityId = room.getId();
            long inviteSymkeyVersion = symkeyStore != null ? symkeyStore.getCurrentVersion(entityId) : 0L;
            mainHandler.post(() -> {
                for (ImListener l : listeners) l.onRoomInfoReceived(entityId, inviteSymkeyVersion);
            });
        }
    }

    /**
     * Handle a rejected room invite from PendingIssueManager.
     * Sends a ROOM_LEAVE to the owner so the owner removes this FID.
     */
    public void handleRejectedRoomInvite(String roomInfoJson) {
        if (roomHandler == null || roomInfoJson == null) return;
        roomHandler.rejectRoomInvite(roomInfoJson);
    }

    /**
     * Check if a target FID has any reachable channels (FUDP/ROAD/DOCK) in their home map.
     */
    private boolean hasReachableChannels(String fid) {
        if (fapiClient == null) return false;
        try {
            com.fc.fc_ajdk.data.fchData.Freer freer = fapiClient.getFreer(fid);
            if (freer == null || freer.getHome() == null || freer.getHome().isEmpty()) {
                return false;
            }
            for (String key : freer.getHome().keySet()) {
                if (key != null && (key.startsWith("DOCK") || key.startsWith("ROAD") || key.startsWith("FUDP"))) {
                    String val = freer.getHome().get(key);
                    if (val != null && !val.isEmpty()) return true;
                }
            }
        } catch (Exception e) {
            TimberLogger.w(TAG, "Failed to check channels for %s: %s", fid, e.getMessage());
        }
        return false;
    }

    // ========== Games in Squares and Rooms (GAME_SPEC) ==========

    /** Every Square's and Room's games on this device. */
    private com.fc.freer.game.GameBoard gameBoard;
    /** What a Room's key or member list is still missing for. */
    private com.fc.freer.game.HeldGames heldGames;
    /** The chat whose screen is in front, if any. */
    private volatile String activeChatId;
    /** When each Square's members were last read from the chain for an unknown sender. */
    private final Map<String, Long> squareRereadAt = new HashMap<>();
    private static final long SQUARE_REREAD_MS = 10_000;
    /** A slow game can outlast the DOCK's default; without these two nobody new could follow it. */
    private static final int SLOW_GAME_KEEP_DAYS = 30;

    public com.fc.freer.game.GameBoard getGameBoard() {
        return gameBoard;
    }

    private void startGames() {
        gameBoard = new com.fc.freer.game.GameBoard(new com.fc.freer.game.GameBoard.Store() {
            @Override
            public Map<String, String> load(String chat) {
                return messagesDb.getAllFromMap("games_" + chat);
            }

            @Override
            public void put(String chat, String key, String value) {
                messagesDb.putInMap("games_" + chat, key, value);
            }

            @Override
            public void clear(String chat) {
                messagesDb.clearMap("games_" + chat);
            }
        }, mainHandler::post);
        heldGames = new com.fc.freer.game.HeldGames(new com.fc.freer.game.HeldGames.Store() {
            @Override
            public Map<String, String> load(String chat) {
                return messagesDb.getAllFromMap("gamesHeld_" + chat);
            }

            @Override
            public void put(String chat, String key, String value) {
                messagesDb.putInMap("gamesHeld_" + chat, key, value);
            }

            @Override
            public void remove(String chat, String key) {
                messagesDb.removeFromMap("gamesHeld_" + chat, key);
            }

            @Override
            public void clear(String chat) {
                messagesDb.clearMap("gamesHeld_" + chat);
            }
        });
        dockRouter.setGameDockCheck((message, dockUrl) -> !hasGameChats(message.getType()) ? Boolean.FALSE
                : dockRegistry.isGroupDock(message.getType() == ImType.SQUARE ? SQUARE : ROOM,
                        message.getTargetId(), dockUrl), this::keepGameItem);
        java.util.function.Function<ImMessage, Integer> keepDays = message -> {
            if (message.getContentType() != ContentType.GAME) return null;
            GameContent c = GameContent.parse(message.getContent());
            if (c == null) return null;
            if (c.op == GameContent.Op.CHALLENGE) {
                return c.clock == GameContent.Clock.SLOW ? SLOW_GAME_KEEP_DAYS : null;
            }
            if (c.op != GameContent.Op.ACCEPT) return null;
            SquareGames.Game game = gameBoard.game(
                    com.fc.freer.game.GameBoard.chatKey(message.getType(), message.getTargetId()), c.gameId);
            return game != null && game.clock == GameContent.Clock.SLOW ? SLOW_GAME_KEEP_DAYS : null;
        };
        squareHandler.setKeepDays(keepDays);
        roomHandler.setKeepDays(keepDays);
        // A key stored just before the app was closed may have left its messages held.
        executor.execute(() -> {
            for (Room room : roomHandler.getAllRooms()) retryHeldGames(room.getId());
        });
    }

    /** Game items fetched before their chat's DOCK was known, by item id: the DOCK's URL, a line break, the item. */
    private static final String GAME_ITEMS_KEPT = "gameItemsKept";
    private static final int MAX_GAME_ITEMS_KEPT = 1024;

    private void keepGameItem(DockItem item, String dockUrl) {
        Map<String, String> kept = messagesDb.getAllFromMap(GAME_ITEMS_KEPT);
        if (kept != null && kept.size() >= MAX_GAME_ITEMS_KEPT && !kept.containsKey(item.getId())) {
            TimberLogger.w(TAG, "Too many game items kept: %s dropped", item.getId());
            return;
        }
        messagesDb.putInMap(GAME_ITEMS_KEPT, item.getId(), dockUrl + "\n" + new com.google.gson.Gson().toJson(item));
        TimberLogger.i(TAG, "Kept game item %s until its chat's DOCK is known", item.getId());
        // The registry may have been completed in between. On the executor, so after any rebuild under way.
        executor.execute(this::routeKeptGameItems);
    }

    /** After the DOCK registry was rebuilt: take in what {@link #keepGameItem} kept. On the {@link #executor}. */
    private void routeKeptGameItems() {
        Map<String, String> kept = messagesDb.getAllFromMap(GAME_ITEMS_KEPT);
        if (kept == null || kept.isEmpty()) return;
        int routed = 0;
        for (Map.Entry<String, String> e : new ArrayList<>(kept.entrySet())) {
            boolean done;
            try {
                String[] parts = e.getValue().split("\n", 2);
                DockItem item = new com.google.gson.Gson().fromJson(parts[1], DockItem.class);
                boolean old = item.getCreateTime() == null
                        || System.currentTimeMillis() - item.getCreateTime() > SLOW_GAME_KEEP_DAYS * 24 * 3_600_000L;
                done = old || dockRouter.routeKept(item, parts[0]);
            } catch (RuntimeException ex) {
                TimberLogger.w(TAG, "Unreadable game item kept: %s", ex.getMessage());
                done = true;
            }
            if (!done) continue;
            messagesDb.removeFromMap(GAME_ITEMS_KEPT, e.getKey());
            routed++;
        }
        if (routed > 0) TimberLogger.i(TAG, "Took in %d of %d kept game items", routed, kept.size());
    }

    /** Games are played in Squares and Rooms, whose one DOCK gives everybody the same order and clock. */
    private static boolean hasGameChats(ImType type) {
        return type == ImType.SQUARE || type == ImType.ROOM;
    }

    /** A game message that is no chat row: everything but a CHALLENGE, and the line for older apps. */
    private static boolean isGameControl(ImMessage message) {
        if (isGameNotice(message)) return true;
        if (message.getContentType() != ContentType.GAME) return false;
        GameContent c = GameContent.parse(message.getContent());
        return c == null || c.op != GameContent.Op.CHALLENGE;
    }

    /** The text sent beside a challenge for apps that do not know games. */
    private static boolean isGameNotice(ImMessage message) {
        return hasGameChats(message.getType()) && message.getContentType() == ContentType.TEXT
                && GameContent.isGameId(message.getThreadId());
    }

    /**
     * Send a game act of ours to a Square or Room. A challenge becomes its card at
     * once; anything else shows as on its way until the DOCK returns it.
     *
     * @return false when it is not valid, or another for the same game is still on its way
     */
    public boolean sendGame(ImType type, String targetId, String json) {
        GameContent c = GameContent.parse(json);
        if (c == null || gameBoard == null || fudpNode == null || !hasGameChats(type)) return false;
        ImMessage message = ImMessage.createGame(type, liveFid, targetId, json);
        message.setIdFromLong(fudpNode.generateMessageId());
        if (!gameBoard.sending(com.fc.freer.game.GameBoard.chatKey(type, targetId), message.getId(), c,
                System.currentTimeMillis())) {
            return false;
        }
        send(message);
        if (c.op == GameContent.Op.CHALLENGE) {
            for (ImListener l : listeners) l.onMessageReceived(message);
            ImMessage notice = ImMessage.createText(type, liveFid, targetId,
                    com.fc.freer.game.GameText.noticeForOlderApps(context, c.kind));
            notice.setThreadId(c.gameId);
            send(notice);
        }
        return true;
    }

    /**
     * A GAME message from its chat's DOCK, signature checked. Our own come
     * back this way too, and only then count: the DOCK's time is what orders
     * them. A new game's challenge becomes its card in the chat.
     */
    private void handleGameMessage(ImMessage message) {
        ImType type = message.getType();
        String targetId = message.getTargetId();
        String sender = message.getSenderId();
        if (gameBoard == null || !hasGameChats(type) || targetId == null || sender == null
                || message.getId() == null || message.getDockTime() == null || message.getDockId() == null) {
            return;
        }
        boolean own = sender.equals(liveFid);
        String chat = com.fc.freer.game.GameBoard.chatKey(type, targetId);
        if (type == ImType.ROOM) {
            Room room = roomHandler.getRoom(targetId);
            if (room == null) return;
            // Its key, or the owner's word that the sender joined, may still be on the way.
            if (SealedRow.isPlaceholder(message.getContent()) || !own && !room.isMember(sender)) {
                boolean kept = heldGames.hold(chat, message);
                TimberLogger.d(TAG, "Game message %s in room %s cannot count yet: %s", message.getId(), targetId,
                        kept ? "held" : "dropped, too many held");
                return;
            }
        } else if (!own && !isSquareMember(targetId, sender)) {
            TimberLogger.w(TAG, "Game message in %s from %s, who is not a member: dropped", targetId, sender);
            return;
        }
        GameContent c = GameContent.parse(message.getContent());
        if (c == null) return;
        long now = System.currentTimeMillis();
        com.fc.freer.game.GameBoard.Noted noted = gameBoard.note(chat, new SquareGames.Item(message.getDockId(),
                message.getDockTime(), sender, message.getId(), message.getContent()), now);

        if (noted == com.fc.freer.game.GameBoard.Noted.OPENED) {
            ImMessage row = messagesDb.get(message.getId());
            if (row == null) {
                message.setUnread(!own);
                message.setStatus(MessageStatus.DELIVERED);
                deliverMessage(message);
            } else if (own && !Boolean.TRUE.equals(row.getDeleted())) {
                row.setStatus(MessageStatus.DELIVERED);
                messagesDb.put(row.getId(), row);
                mainHandler.post(() -> {
                    for (ImListener l : listeners) l.onMessageSent(row);
                });
            }
        } else if (noted == com.fc.freer.game.GameBoard.Noted.CHANGED && !own
                && (c.op == GameContent.Op.MOVE || c.op == GameContent.Op.ACCEPT
                || c.op == GameContent.Op.MARK || c.op == GameContent.Op.DISPUTE)) {
            SquareGames.Game game = gameBoard.game(chat, c.gameId);
            fillGame(type, targetId, game);
            if (game != null && liveFid.equals(game.toMove()) && !targetId.equals(activeChatId)
                    && game.statusAt(gameBoard.dockTime(chat, now)) == SquareGames.Status.PLAYING) {
                noteMyMove(type, targetId);
            }
        }
    }

    /**
     * Take in the game messages of a Room that were waiting for its key or for
     * its member list. On the {@link #executor}, like every GAME message.
     */
    private void retryHeldGames(String roomId) {
        if (roomId == null || heldGames == null || roomHandler == null) return;
        Room room = roomHandler.getRoom(roomId);
        if (room == null) return;
        String chat = com.fc.freer.game.GameBoard.chatKey(ImType.ROOM, roomId);
        for (ImMessage message : heldGames.held(chat, System.currentTimeMillis())) {
            if (SealedRow.isPlaceholder(message.getContent()) && !openHeld(message, roomId)) continue;
            if (!liveFid.equals(message.getSenderId()) && !room.isMember(message.getSenderId())) continue;
            // Let go only once it is on the board: a crash between must not lose it.
            handleGameMessage(message);
            heldGames.release(chat, message);
        }
    }

    private boolean openHeld(ImMessage message, String roomId) {
        if (message.getBody() == null || symkeyStore == null) return false;
        long version = message.getSymkeyVersion() != null ? message.getSymkeyVersion() : 1L;
        for (byte[] symkey : symkeyStore.getSymkeys(roomId, version)) {
            if (ImMessageBody.openWithSymkey(message, symkey)) {
                message.setBody(null);
                return true;
            }
        }
        return false;
    }

    /** The games asked for again, each with the number of moves it stood at. */
    private final java.util.Set<String> gamesFilled = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * A game with moves missing in between: have its chat's DOCK hand over again what
     * it still holds, once for each position and login.
     */
    public void fillGame(ImType type, String targetId, SquareGames.Game game) {
        if (game == null || !game.isCatchingUp() || dockScheduler == null || !hasGameChats(type)) return;
        String url = dockRegistry.getDockUrl(type == ImType.SQUARE ? SQUARE : ROOM, targetId);
        if (url == null || !gamesFilled.add(game.id + "|" + game.moveCount())) return;
        TimberLogger.i(TAG, "Game %s misses moves after %d: fetching its chat again", game.id, game.moveCount());
        dockScheduler.fetchAgain(url, targetId);
    }

    /** It is my turn in a game of a chat not on screen: count it on the chat's row. */
    private void noteMyMove(ImType type, String targetId) {
        Conversation conv = conversationsDb.get(type.name() + "_" + targetId);
        if (conv == null) return;
        conv.incrementUnread();
        conv.setLastMessageContent(context.getString(R.string.game_your_move));
        conv.setLastMessageSenderName(null);
        conv.setLastActiveAt(System.currentTimeMillis());
        conversationsDb.put(conv.getId(), conv);
        mainHandler.post(() -> {
            for (ImListener l : listeners) l.onConversationUpdated(conv);
        });
    }

    /**
     * Whether a FID is a member of a Square, reading the Square again when this
     * device's copy says no: it may have just joined (FIMP3 §8.2). At most every
     * 10 s, so strangers' posts cannot make us ask for each one. When the
     * chain cannot be read, the member's post is kept rather than lost.
     */
    private boolean isSquareMember(String squareId, String fid) {
        if (squareHandler.isMember(squareId, fid)) return true;
        long now = System.currentTimeMillis();
        Long last = squareRereadAt.get(squareId);
        if (last != null && now - last < SQUARE_REREAD_MS) return false;
        Square square = squareHandler.rereadSquare(squareId);
        if (square == null || square.getMembers() == null) return true;
        squareRereadAt.put(squareId, now);
        return square.getMembers().contains(fid);
    }

    // ========== Message Queue.MessageSender Implementation ==========
    
    @Override
    public MessageQueue.SendResult sendMessage(ImMessage message) {
        if (message == null || message.getType() == null) return MessageQueue.SendResult.FAIL_PERMANENT;
        
        return switch (message.getType()) {
            case P2P -> p2pHandler.send(message);
            case SQUARE -> squareHandler.send(message);
            case TEAM -> teamHandler.send(message);
            case ROOM -> roomHandler.send(message);
        };
    }
    
    // ========== Voice calls (VOICE_SPEC §3) ==========

    /** When an INVITE last made me read my own home.CALL again. */
    private volatile long ownCallRecheckedMs;

    private void startCallSignaller(byte[] userPrikey) {
        callSignaller = new CallSignaller(liveFid, userPrikey, this::sendCallSignal, this::recordCall,
                System::currentTimeMillis);
        callSignaller.setRelayPolicy(this::acceptsCallRelay);
        com.fc.freer.call.CallManager.getInstance(context).attach(liveFid, callSignaller);
        com.fc.freer.call.MeetingManager meetings = com.fc.freer.call.MeetingManager.getInstance(context);
        callSignaller.setAlsoBusy(meetings::isActive); // one call or meeting at a time (§3.2)
        meetings.attach(liveFid, userPrikey, new MeetingHooks());
        callTicker = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "call-signal-tick");
            t.setDaemon(true);
            return t;
        });
        callTicker.scheduleWithFixedDelay(() -> {
            try {
                callSignaller.tick();
            } catch (RuntimeException e) {
                TimberLogger.w(TAG, "Call tick failed: %s", e.getMessage());
            }
        }, 1, 1, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** The callee's CALL service, or null if it has none. Blocking: not on the main thread. */
    public P2pHandler.CallRelay resolveCallRelay(String peerFid) {
        return p2pHandler == null ? null : p2pHandler.resolveCallRelay(peerFid);
    }

    /**
     * I answer only on my own home.CALL (§6.2). A debug build with a relay
     * override also answers on that relay, for testing before one is on chain.
     */
    private boolean acceptsCallRelay(com.fc.fc_ajdk.call.CallSignal.Relay relay) {
        String override = com.fc.freer.call.CallManager.getInstance(context).relayOverride();
        if (!override.isEmpty() && relay != null && override.equalsIgnoreCase(relay.url())) return true;
        return p2pHandler != null && p2pHandler.isMyCallRelay(relay);
    }

    /** Call signalling for this identity; null before {@link #initialize}. */
    public CallSignaller getCallSignaller() {
        return callSignaller;
    }

    /**
     * A CALL message, already decoded and signature-checked. Accepted peers go
     * to the signaller; a stranger's INVITE does not ring but is held as a
     * message request, shown as a missed call, through the same gate as a
     * stranger's first message (§3.2). Anything else from a stranger is dropped.
     */
    private void handleCallMessage(ImMessage message) {
        if (message.getType() == ImType.TEAM || message.getType() == ImType.ROOM) {
            handleMeetingMessage(message);
            return;
        }
        String sender = message.getSenderId();
        if (callSignaller == null || message.getType() != ImType.P2P || sender == null || sender.equals(liveFid)) {
            return;
        }
        com.fc.fc_ajdk.call.MeetingSignal meeting = com.fc.fc_ajdk.call.MeetingSignal.fromJson(message.getContent());
        if (meeting != null && meeting.entityId != null) {
            handleMeetingDirect(message, meeting);
            return;
        }
        CallSignal signal = CallSignal.fromJson(message.getContent());
        if (signal == null || contactPolicy.isBlacklisted(sender)) return;
        TimberLogger.i(TAG, "Call signal %s in: call %s from %s", signal.op, signal.callId, sender);

        boolean accepted = contactPolicy.isWhitelisted(sender);
        if (!accepted && isAutoAcceptContact(sender)) {
            acceptStranger(sender);
            accepted = true;
        }
        if (accepted) {
            long now = System.currentTimeMillis();
            if (signal.op == CallSignal.Op.INVITE && !acceptsCallRelay(signal.relay)
                    && p2pHandler != null && now - ownCallRecheckedMs > 10_000) {
                // My home.CALL may have changed on another device since this one read it:
                // read it again before answering REJECT relay. At most every 10 s, so INVITEs
                // naming other relays cannot make me ask the chain on every one.
                ownCallRecheckedMs = now;
                CallSignaller signaller = callSignaller;
                P2pHandler handler = p2pHandler;
                new Thread(() -> {
                    handler.refreshMyHome();
                    signaller.onSignal(sender, message.getId(), signal);
                }, "call-own-home").start();
                return;
            }
            callSignaller.onSignal(sender, message.getId(), signal);
            return;
        }
        if (signal.op != CallSignal.Op.INVITE || messagesDb.get(message.getId()) != null) return;
        boolean firstContact = pendingIssueManager == null
                || pendingIssueManager.getIssue("STRANGER_PEER_" + sender) == null;
        quarantineMessage(message);
        if (firstContact && contactPolicy.getStrategy() == ContactPolicy.Strategy.ACCEPT_ALL) {
            requestStrangerConfirmation(sender);
        }
    }

    /**
     * A meeting signal in a Room or Team chat (§3.3), already decrypted with
     * the entity's symkey and signature-checked. Only a member's counts
     * (FIMP2 §8.4, FIMP4 §8.2). A new meeting's MEETING_START becomes its card
     * in the chat; everything else only changes the card.
     */
    private void handleMeetingMessage(ImMessage message) {
        String sender = message.getSenderId();
        String entityId = message.getTargetId();
        com.fc.fc_ajdk.call.MeetingSignal s = com.fc.fc_ajdk.call.MeetingSignal.fromJson(message.getContent());
        if (s == null || sender == null || entityId == null) return;
        if (!isEntityMember(message.getType(), entityId, sender)) {
            TimberLogger.w(TAG, "Meeting signal %s in %s from %s, who is not a member: dropped", s.op, entityId, sender);
            return;
        }
        com.fc.freer.call.MeetingBoard.Result r = com.fc.freer.call.MeetingManager.getInstance(context)
                .onChatSignal(message.getType().name(), entityId, sender, s);
        TimberLogger.i(TAG, "Meeting signal %s for %s in %s from %s: %s", s.op, s.meetingId, entityId, sender, r);
        if (r != com.fc.freer.call.MeetingBoard.Result.NEW || messagesDb.get(message.getId()) != null) return;
        message.setUnread(!sender.equals(liveFid));
        messagesDb.put(message.getId(), message);
        addToConversationIndex(message);
        updateConversation(message);
        mainHandler.post(() -> {
            for (ImListener l : listeners) l.onMessageReceived(message);
        });
    }

    /**
     * A 1:1 invitation to a chosen-people meeting, or its end (Decision 20).
     * It counts only from a member of the Room or Team it names, and only if
     * this identity is one too: membership is what an invitation vouches for.
     * The key goes into the SymkeyStore, encrypted like any symkey; the card
     * goes into this device's copy of the chat, and nowhere else.
     */
    private void handleMeetingDirect(ImMessage message, com.fc.fc_ajdk.call.MeetingSignal s) {
        String sender = message.getSenderId();
        if (contactPolicy.isBlacklisted(sender)) return;
        ImType type;
        try {
            type = ImType.valueOf(s.entityType);
        } catch (RuntimeException e) {
            return;
        }
        if (!isEntityMember(type, s.entityId, sender) || !isEntityMember(type, s.entityId, liveFid)) {
            TimberLogger.w(TAG, "Meeting %s for %s from %s: not both members; dropped", s.op, s.entityId, sender);
            return;
        }
        if (s.op == com.fc.fc_ajdk.call.MeetingSignal.Op.MEETING_INVITE) {
            byte[] key = s.keyBytes();
            if (symkeyStore == null || key == null) return;
            symkeyStore.put(s.meetingId, s.symkeyVersion, key);
            java.util.Arrays.fill(key, (byte) 0);
        }
        com.fc.freer.call.MeetingBoard.Result r = com.fc.freer.call.MeetingManager.getInstance(context)
                .onDirectSignal(sender, s);
        TimberLogger.i(TAG, "Meeting %s for %s in %s from %s: %s", s.op, s.meetingId, s.entityId, sender, r);
        if (s.op == com.fc.fc_ajdk.call.MeetingSignal.Op.MEETING_INVITE && r == com.fc.freer.call.MeetingBoard.Result.NEW) {
            storeMeetingCard(type, s.entityId, sender, s.withoutKey(), message.getTimestamp());
        }
    }

    /** A meeting card in this device's copy of a Room or Team chat; sent to no one. */
    private void storeMeetingCard(ImType type, String entityId, String hostFid,
                                  com.fc.fc_ajdk.call.MeetingSignal card, Long timestamp) {
        if (card == null) return;
        ImMessage m = ImMessage.createCall(type, hostFid, entityId, card.toJson());
        if (fudpNode != null) m.setIdFromLong(fudpNode.generateMessageId());
        else m.setId("meeting-" + card.meetingId);
        m.setTimestamp(timestamp != null ? timestamp : System.currentTimeMillis());
        m.setStatus(hostFid.equals(liveFid) ? MessageStatus.SENT : MessageStatus.DELIVERED);
        m.setUnread(!hostFid.equals(liveFid));
        messagesDb.put(m.getId(), m);
        addToConversationIndex(m);
        updateConversation(m);
        mainHandler.post(() -> {
            for (ImListener l : listeners) l.onMessageReceived(m);
        });
    }

    /**
     * A meeting card already in the chat whose meeting the board does not know,
     * such as one decrypted after its key arrived: learn it now, with the same
     * membership check. Runs on the caller's thread.
     */
    public void noteMeetingCard(ImMessage message) {
        if (message == null || message.getContentType() != ContentType.CALL) return;
        String sender = message.getSenderId();
        String entityId = message.getTargetId();
        com.fc.fc_ajdk.call.MeetingSignal s = com.fc.fc_ajdk.call.MeetingSignal.fromJson(message.getContent());
        if (s == null || sender == null || entityId == null || !isEntityMember(message.getType(), entityId, sender)) {
            return;
        }
        com.fc.freer.call.MeetingManager.getInstance(context).onChatSignal(message.getType().name(), entityId, sender, s);
    }

    private boolean isEntityMember(ImType type, String entityId, String fid) {
        if (isEntityOwner(entityId, fid)) return true;
        if (type == ImType.TEAM) return teamHandler != null && teamHandler.isMember(entityId, fid);
        if (type == ImType.ROOM) {
            Room room = roomHandler != null ? roomHandler.getRoom(entityId) : null;
            return room != null && room.isMember(fid);
        }
        return false;
    }

    /** What meetings need from this identity (§8): posting cards, the relay, and the entity's symkeys. */
    private final class MeetingHooks implements com.fc.freer.call.MeetingManager.Hooks {
        @Override
        public void post(String entityType, String entityId, com.fc.fc_ajdk.call.MeetingSignal signal) {
            ImMessage m = ImMessage.createCall(ImType.valueOf(entityType), liveFid, entityId, signal.toJson());
            send(m);
            // A new card shows in the open chat at once, as a message typed there would.
            if (!isMeetingControl(m)) {
                mainHandler.post(() -> {
                    for (ImListener l : listeners) l.onMessageReceived(m);
                });
            }
        }

        /**
         * The entity's own home.CALL, and nothing else (§8): a meeting's members
         * reveal their IPs to its relay, so only the group chooses it, never the
         * starter's service or a default. None means no meetings. A debug build's
         * relay override wins, as for 1:1 calls, for testing before one is on chain.
         */
        @Override
        public CallSignal.Relay relayFor(String entityType, String entityId) {
            String override = com.fc.freer.call.CallManager.getInstance(context).relayOverride();
            if (!override.isEmpty()) return new CallSignal.Relay(override);
            Map<String, String> home = null;
            if (ImType.TEAM.name().equals(entityType) && teamHandler != null) {
                Team team = teamHandler.loadTeamInfo(entityId);
                home = team != null ? team.getHome() : null;
            } else if (ImType.ROOM.name().equals(entityType) && roomHandler != null) {
                Room room = roomHandler.getRoom(entityId);
                home = room != null ? room.getHome() : null;
            }
            return callRelay(home);
        }

        @Override
        public void meetingDocks(String entityType, String entityId) {
            setMeetingDocks(entityType, entityId);
        }

        @Override
        public void storeKey(String keyEntity, long version, byte[] key) {
            if (symkeyStore != null) symkeyStore.put(keyEntity, version, key);
        }

        @Override
        public void forgetKey(String keyEntity) {
            if (symkeyStore != null) symkeyStore.forget(keyEntity);
        }

        /** On every channel at once, as a call signal: an invitation is meant to arrive now (§6.3). */
        @Override
        public void sendDirect(String fid, com.fc.fc_ajdk.call.MeetingSignal signal) {
            ImMessage m = ImMessage.createCall(ImType.P2P, liveFid, fid, signal.toJson());
            if (fudpNode != null) m.setIdFromLong(fudpNode.generateMessageId());
            executor.execute(() -> {
                boolean any = p2pHandler.sendCallSignal(m);
                TimberLogger.i(TAG, "Meeting %s for %s to %s: %s", signal.op, signal.meetingId, fid,
                        any ? "sent" : "found no channel");
            });
        }

        @Override
        public void storeCard(String entityType, String entityId, String hostFid,
                              com.fc.fc_ajdk.call.MeetingSignal card) {
            executor.execute(() -> storeMeetingCard(ImType.valueOf(entityType), entityId, hostFid, card,
                    System.currentTimeMillis()));
        }

        @Override
        public String entityName(String entityType, String entityId) {
            if (ImType.ROOM.name().equals(entityType)) {
                Room room = roomHandler != null ? roomHandler.getRoom(entityId) : null;
                return room != null ? room.getName() : null;
            }
            Team team = teamHandler != null ? teamHandler.getTeam(entityId) : null;
            return team != null ? team.getStdName() : null;
        }

        @Override
        public com.fc.freer.call.MeetingManager.Keys keys() {
            return new com.fc.freer.call.MeetingManager.Keys() {
                @Override
                public List<byte[]> symkeys(String entityId, long version) {
                    return symkeyStore == null ? List.of() : symkeyStore.getSymkeys(entityId, version);
                }

                @Override
                public long currentVersion(String entityId) {
                    return symkeyStore == null ? -1 : symkeyStore.getCurrentVersion(entityId);
                }

                @Override
                public void request(String entityId, long version) {
                    requestSymkey(entityId, version, null);
                }
            };
        }
    }

    /** A service's on-chain record, or null if it cannot be read. Blocking: not on the main thread. */
    public static com.fc.fc_ajdk.data.feipData.Service serviceRecord(String sid) {
        ImManager im = com.fc.freer.manager.FidManager.getInstance().getImManager();
        FapiClient client = im == null ? null : im.fapiClient;
        return client == null ? null : client.getHomeServiceResolver().getService(sid, client);
    }

    /** The CALL service a Room's or Team's home names, with its id and key when it names one by id. */
    private CallSignal.Relay callRelay(Map<String, String> home) {
        if (home == null || fapiClient == null) return null;
        String value = home.get(com.fc.fc_ajdk.constants.Constants.CALL_NO1_NRC7);
        if (value == null || value.isEmpty()) return null;
        com.fc.fc_ajdk.fapi.client.HomeServiceResolver resolver = fapiClient.getHomeServiceResolver();
        String url = resolver.resolveFromHome(home, com.fc.fc_ajdk.constants.Constants.CALL_NO1_NRC7, fapiClient);
        if (url == null) return null;
        String sid = com.fc.fc_ajdk.fapi.client.HomeServiceResolver.isUrl(value) ? null
                : com.fc.fc_ajdk.fapi.client.HomeServiceResolver.extractSid(value);
        com.fc.fc_ajdk.data.feipData.Service service = resolver.getService(sid, fapiClient);
        return new CallSignal.Relay(url, service == null ? null : service.getDealerPubkey(), sid);
    }

    /** Signals leave on every channel at once, not through the retry queue (§6.3). */
    private void sendCallSignal(String peerFid, CallSignal signal) {
        ImMessage m = ImMessage.createCall(ImType.P2P, liveFid, peerFid, signal.toJson());
        if (fudpNode == null) {
            TimberLogger.w(TAG, "No FUDP node: call signal to %s not sent", peerFid);
            return;
        }
        m.setIdFromLong(fudpNode.generateMessageId());
        executor.execute(() -> {
            if (p2pHandler.sendCallSignal(m)) {
                TimberLogger.i(TAG, "Call signal %s out: call %s to %s", signal.op, signal.callId, peerFid);
            } else {
                TimberLogger.w(TAG, "Call signal %s to %s found no channel", signal.op, peerFid);
            }
        });
    }

    /**
     * A local entry in the chat with {@code peerFid}: "Call, 4:12", "Missed
     * call", "Declined". Built from the signalling, never sent (§10).
     */
    private void recordCall(String peerFid, CallSignaller.CallRecord r) {
        executor.execute(() -> {
            Map<String, Object> body = new java.util.LinkedHashMap<>();
            body.put("record", r.kind().name());
            body.put("outgoing", r.outgoing());
            body.put("duration", r.durationMs());
            body.put("callId", r.callId());
            String json = new com.google.gson.Gson().toJson(body);
            ImMessage m = r.outgoing()
                    ? ImMessage.createCall(ImType.P2P, liveFid, peerFid, json)
                    : ImMessage.createCall(ImType.P2P, peerFid, liveFid, json);
            if (fudpNode != null) m.setIdFromLong(fudpNode.generateMessageId());
            else m.setId("call-" + r.callId() + "-" + r.kind());
            m.setTimestamp(r.atMs());
            m.setStatus(r.outgoing() ? MessageStatus.SENT : MessageStatus.DELIVERED);
            m.setUnread(!r.outgoing() && r.kind() == CallSignaller.CallRecord.Kind.MISSED);
            messagesDb.put(m.getId(), m);
            addToConversationIndex(m);
            updateConversation(m);
            mainHandler.post(() -> {
                for (ImListener l : listeners) l.onMessageReceived(m);
            });
        });
    }

    // ========== Handler.MessageListener Implementation ==========
    
    @Override
    public void onMessageReceived(ImMessage message) {
        executor.execute(() -> {
            // A content type this version does not know: drop it quietly rather
            // than show its content as text (VOICE_SPEC §3.1). The type byte is
            // always on the wire, so null means only "newer than this app".
            if (message.getContentType() == null) {
                TimberLogger.d(TAG, "Dropping message %s of an unknown content type", message.getId());
                return;
            }

            if (message.getContentType() == ContentType.CALL) {
                handleCallMessage(message);
                return;
            }

            if (message.getContentType() == ContentType.GAME) {
                handleGameMessage(message);
                return;
            }
            // The line beside a challenge is for apps that do not know games.
            if (isGameNotice(message)) return;

            if (handleHistoryMessage(message)) {
                return;
            }

            if (handleSymkeyMessage(message)) {
                return;
            }

            if (handleRoomInfoMessage(message)) {
                return;
            }

            if (handleRoomLeaveMessage(message)) {
                return;
            }

            if (handleRoomAcceptMessage(message)) {
                return;
            }

            if (handleRoomDisbandMessage(message)) {
                return;
            }

            if (handleRoomRemovedMessage(message)) {
                return;
            }

            if (MessageAmend.isAmend(message)) {
                handleAmend(message);
                return;
            }

            String senderId = message.getSenderId();

            // Fix 1: Dedup self-sent group messages already stored by send()
            if (liveFid != null && liveFid.equals(senderId)) {
                ImMessage existing = messagesDb.get(message.getId());
                if (existing != null) {
                    if (existing.getStatus() == MessageStatus.SENT
                            || existing.getStatus() == MessageStatus.PENDING) {
                        existing.setStatus(MessageStatus.DELIVERED);
                        existing.setDeliveredAt(System.currentTimeMillis());
                        messagesDb.put(existing.getId(), existing);
                        mainHandler.post(() -> {
                            for (ImListener l : listeners) l.onMessageSent(existing);
                        });
                    }
                    return;
                }
            }

            // Fix 4: Null sender (malformed message) bypasses contact policy
            if (senderId == null) {
                deliverMessage(message);
                return;
            }

            // Dedup: skip messages already in the DB (defence against re-delivery
            // when the DOCK cursor resets after a transient network error).
            if (messagesDb.get(message.getId()) != null) {
                TimberLogger.d(TAG, "Skipping duplicate incoming message: %s", message.getId());
                return;
            }

            // Group channels (SQUARE/TEAM/ROOM) are not subject to the stranger
            // strategy: SQUARE is open, and TEAM/ROOM membership already implies
            // the user accepted the conversation. Only P2P goes through the gate.
            if (message.getType() != ImType.P2P) {
                deliverMessage(message);
                return;
            }

            // Unified receive gate — same behaviour across FUDP/ROAD/DOCK, since
            // every channel funnels through here.

            // Established / accepted partner — deliver directly.
            if (contactPolicy.isWhitelisted(senderId)) {
                deliverMessage(message);
                return;
            }

            // Explicitly blocked — drop silently.
            if (contactPolicy.isBlacklisted(senderId)) {
                return;
            }

            // Address-book contact with auto-accept enabled — accept and deliver.
            if (isAutoAcceptContact(senderId)) {
                acceptStranger(senderId);
                deliverMessage(message);
                return;
            }

            // Unknown sender — hold the message and require user confirmation
            // before starting a new conversation.
            boolean firstContact = pendingIssueManager == null
                    || pendingIssueManager.getIssue("STRANGER_PEER_" + senderId) == null;
            quarantineMessage(message);

            // Surface the confirmation prompt once per stranger (on first contact),
            // unless the user chose to reject strangers outright (CONTACTS_ONLY /
            // ACCEPT_NONE), in which case the message stays held as a message
            // request (badge only, no prompt).
            if (firstContact && contactPolicy.getStrategy() == ContactPolicy.Strategy.ACCEPT_ALL) {
                requestStrangerConfirmation(senderId);
            }
        });
    }
    
    @Override
    public void onMessageSent(ImMessage message) {
        handleMessageSent(message);
    }
    
    @Override
    public void onDeliveryStatusChanged(String peerId, String messageId, MessageStatus status) {
        executor.execute(() -> {
            ImMessage message = messagesDb.get(messageId);
            if (message == null) {
                // Not ours, or already purged. Receipts for room control and
                // team notifications land here too: those are never stored.
                TimberLogger.d(TAG, "Status %s for unknown message %s, ignoring", status, messageId);
                return;
            }

            // Only the peer we sent it to may report on it. Message ids are
            // unique per sender, not globally, so without this a peer that
            // guessed an id could mark a message we sent to someone else as
            // read, or stamp a status onto a message we received.
            if (!liveFid.equals(message.getSenderId())
                    || peerId == null || !peerId.equals(message.getTargetId())) {
                TimberLogger.w(TAG, "Rejecting %s for %s from %s: not that peer's to report",
                        status, messageId, peerId);
                return;
            }

            int current = deliveryRank(message.getStatus());
            int incoming = deliveryRank(status);
            if (current < 0 || incoming <= current) {
                TimberLogger.d(TAG, "Ignoring %s for %s: already %s", status, messageId, message.getStatus());
                return;
            }

            message.setStatus(status);
            if (status == MessageStatus.DELIVERED) {
                message.setDeliveredAt(System.currentTimeMillis());
            } else if (status == MessageStatus.READ) {
                message.setReadAt(System.currentTimeMillis());
            }
            messagesDb.put(message.getId(), message);

            mainHandler.post(() -> {
                for (ImListener l : listeners) l.onMessageSent(message);
            });
        });
    }

    /**
     * Delivery progress ranking, used to keep receipt-driven status monotonic.
     * <p>
     * Delivered and read receipts travel independently and can overtake each
     * other -- a read receipt may come back over FUDP while the delivery
     * receipt for the same message is still resting in a DOCK -- so a status
     * update is applied only when it moves the message forward.
     * <p>
     * FAILED ranks below SENT on purpose: a receipt is proof the message
     * actually arrived, so it supersedes a local send failure. QUARANTINED and
     * IMPORTED describe received messages, which we never sent and can hold no
     * receipt for; they rank -1 so a stray receipt cannot overwrite them.
     */
    private static int deliveryRank(MessageStatus status) {
        if (status == null) return 0;
        return switch (status) {
            case PENDING, FAILED -> 0;
            case SENT -> 1;
            case DELIVERED -> 2;
            case READ -> 3;
            case QUARANTINED, IMPORTED -> -1;
        };
    }
    
    @Override
    public void onError(String error) {
        mainHandler.post(() -> {
            for (ImListener l : listeners) l.onError(error);
        });
    }
    
    // ========== Quarantine ==========

    /**
     * Store a stranger's message in quarantine instead of the regular conversation.
     */
    private void quarantineMessage(ImMessage message) {
        String senderId = message.getSenderId();
        int existing = countQuarantinedMessages(senderId);
        if (existing >= MAX_QUARANTINE_PER_STRANGER) {
            TimberLogger.d(TAG, "Quarantine limit reached for %s, dropping message", senderId);
            return;
        }

        message.setStatus(MessageStatus.QUARANTINED);
        message.setUnread(true);
        applyPendingAmends(message, false);
        messagesDb.put(message.getId(), message);
        addToQuarantineIndex(message);

        int newCount = existing + 1;
        if (pendingIssueManager != null) {
            pendingIssueManager.updateStrangerMessageCount(senderId, message.getContent());
        }

        TimberLogger.d(TAG, "Message quarantined from %s (count=%d)", senderId, newCount);
        mainHandler.post(() -> {
            for (ImListener l : listeners) l.onStrangerMessageReceived(senderId, newCount);
        });
    }

    /**
     * Promote all quarantined messages from a sender into normal conversations.
     * Called when the user accepts a stranger peer issue.
     */
    public void promoteQuarantinedMessages(String senderFid) {
        executor.execute(() -> {
            List<ImMessage> quarantined = getQuarantinedMessages(senderFid, 0);
            if (quarantined.isEmpty()) return;

            for (ImMessage msg : quarantined) {
                msg.setStatus(MessageStatus.DELIVERED);
                msg.setDeliveredAt(System.currentTimeMillis());
                messagesDb.put(msg.getId(), msg);
                addToConversationIndex(msg);
                updateConversation(msg);
                // An invitation held behind the stranger gate is actionable only now.
                noteTeamNotification(msg);
            }

            removeQuarantineIndex(senderFid);
            TimberLogger.i(TAG, "Promoted %d quarantined messages from %s", quarantined.size(), senderFid);

            mainHandler.post(() -> {
                for (ImMessage msg : quarantined) {
                    for (ImListener l : listeners) l.onMessageReceived(msg);
                }
            });
        });
    }

    /**
     * Delete all quarantined messages from a sender.
     * Called when the user rejects a stranger peer issue.
     */
    public void purgeQuarantinedMessages(String senderFid) {
        executor.execute(() -> {
            List<ImMessage> quarantined = getQuarantinedMessages(senderFid, 0);
            for (ImMessage msg : quarantined) {
                messagesDb.remove(msg.getId());
            }
            removeQuarantineIndex(senderFid);
            TimberLogger.i(TAG, "Purged %d quarantined messages from %s", quarantined.size(), senderFid);
        });
    }

    // ========== Quarantine Index ==========

    private String quarantineIndexKey(String senderFid) {
        return "quar_" + senderFid;
    }

    private void addToQuarantineIndex(ImMessage message) {
        if (message == null || message.getId() == null || message.getSenderId() == null) return;

        String key = quarantineIndexKey(message.getSenderId());
        if (!messagesDb.getListNames().contains(key)) {
            messagesDb.createList(key, String.class);
        }

        List<String> existing = messagesDb.getAllFromList(key);
        if (existing == null || !existing.contains(message.getId())) {
            messagesDb.addToList(key, message.getId());
        }
    }

    private void removeQuarantineIndex(String senderFid) {
        String key = quarantineIndexKey(senderFid);
        if (messagesDb.getListNames().contains(key)) {
            messagesDb.clearList(key);
        }
    }

    /**
     * Get quarantined messages from a sender.
     * @param limit max messages (0 = unlimited)
     */
    public List<ImMessage> getQuarantinedMessages(String senderFid, int limit) {
        String key = quarantineIndexKey(senderFid);
        List<String> index = messagesDb.getAllFromList(key);
        if (index == null || index.isEmpty()) return new ArrayList<>();

        List<ImMessage> result = new ArrayList<>();
        for (String msgId : index) {
            ImMessage msg = messagesDb.get(msgId);
            if (msg != null && msg.getStatus() == MessageStatus.QUARANTINED) {
                result.add(msg);
                if (limit > 0 && result.size() >= limit) break;
            }
        }
        return result;
    }

    /**
     * Count quarantined messages from a sender.
     */
    public int countQuarantinedMessages(String senderFid) {
        String key = quarantineIndexKey(senderFid);
        long size = messagesDb.getListSize(key);
        return (int) Math.max(0, size);
    }

    // ========== Internal Handlers ==========
    
    private void notifyPresenceChanged(String fid, boolean online) {
        mainHandler.post(() -> {
            for (ImListener l : listeners) l.onPresenceChanged(fid, online);
        });
    }
    
    private void handleIncomingBytes(byte[] data, String senderFid, long fudpMessageId) {
        if (data == null || data.length == 0) return;
        
        executor.execute(() -> {
            try {
                ImMessage message = ImMessage.fromWireBytes(data);
                
                if (message == null) {
                    TimberLogger.w(TAG, "Failed to parse incoming wire bytes");
                    return;
                }
                
                if (message.getId() == null) {
                    message.setIdFromLong(fudpMessageId);
                }

                // Only the chat's DOCK gives a game message its time (GAME_SPEC §4). Dropped
                // before the guard remembers it: the DOCK's copy must still be taken in.
                if (message.getContentType() == ContentType.GAME) return;

                if (inboundGuard != null && !inboundGuard.admit(message, null)) {
                    return;
                }
                
                if (message.getType() == ImType.P2P && senderFid != null) {
                    p2pHandler.updatePeerBook(senderFid, null, null);
                }
                
                switch (message.getType()) {
                    case P2P -> p2pHandler.handleIncoming(message);
                    case SQUARE -> squareHandler.handleIncoming(message);
                    case TEAM -> teamHandler.handleIncoming(message);
                    case ROOM -> roomHandler.handleIncoming(message);
                }
                
            } catch (Exception e) {
                TimberLogger.e(TAG, "Error handling incoming message: %s", e.getMessage());
            }
        });
    }
    
    private void handleMessageSent(ImMessage message) {
        if (message.getContentType() == ContentType.RECEIPT) {
            TimberLogger.d(TAG, "Receipt sent silently: id=%s, target=%s", message.getId(), message.getTargetId());
            return;
        }
        if (isRoomControlType(message.getContentType())) {
            TimberLogger.d(TAG, "Room control message sent silently: type=%s, target=%s",
                    message.getContentType(), message.getTargetId());
            return;
        }
        if (isTeamNotification(message)) {
            TimberLogger.d(TAG, "Team notification sent silently: target=%s", message.getTargetId());
            return;
        }
        if (isGameControl(message)) return; // on the board once the DOCK returns it
        
        executor.execute(() -> {
            if (message.getStatus() == null || message.getStatus() == MessageStatus.PENDING) {
                message.setStatus(MessageStatus.SENT);
            }
            // Deleted here while it was going out: keep the blank stub, not the words.
            if (!isLocallyDeleted(message.getId())) messagesDb.put(message.getId(), message);
            
            if (message.getType() == ImType.P2P && message.getDeliveryMethod() != null) {
                String targetFid = message.getTargetId();
                TalkPartner partner = talkPartnersDb.get(targetFid);
                if (partner != null) {
                    partner.setLastTalkVia(message.getDeliveryMethod().name());
                    partner.setLastTalkedAt(System.currentTimeMillis());
                    talkPartnersDb.put(partner.getFid(), partner);
                }
            }
            
            mainHandler.post(() -> {
                for (ImListener l : listeners) l.onMessageSent(message);
            });
        });
    }
    
    private void handleMessageFailed(ImMessage message, String reason) {
        // Receipts are background traffic the user never sent and cannot act
        // on: storing one would put a message in the DB under the receipt's own
        // id, and toasting would blame the user for someone else's dead DOCK.
        // The cost of giving up is that the peer's message stays on SENT.
        if (message.getContentType() == ContentType.RECEIPT) {
            TimberLogger.w(TAG, "Receipt for %s to %s gave up after retries: %s",
                    message.getRequestId(), message.getTargetId(), reason);
            return;
        }
        if (isGameNotice(message)) return; // the challenge itself went its own way
        if (message.getContentType() == ContentType.GAME && gameBoard != null) gameBoard.failed(message.getId());

        executor.execute(() -> {
            message.setStatus(MessageStatus.FAILED);
            if (!isRoomControlType(message.getContentType()) && !isGameControl(message)
                    && !isLocallyDeleted(message.getId())) {
                messagesDb.put(message.getId(), message);
            }

            mainHandler.post(() -> {
                for (ImListener l : listeners) l.onError("Message failed: " + reason);
            });
        });
    }
    
    private void updateConversation(ImMessage message) {
        String convId = message.getType().name() + "_" + 
                (message.getType() == ImType.P2P 
                        ? message.getConversationPartnerId(liveFid) 
                        : message.getTargetId());
        
        Conversation conv = conversationsDb.get(convId);
        
        if (conv == null) {
            conv = Conversation.fromMessage(message, liveFid);
        } else {
            conv.updateWithMessage(message);
            if (!message.isOutgoing(liveFid)) {
                conv.incrementUnread();
            }
        }
        
        if (conv.getDisplayName() == null && message.getType() == ImType.P2P) {
            String partnerId = message.getConversationPartnerId(liveFid);
            TalkPartner partner = talkPartnersDb.get(partnerId);
            if (partner != null && partner.getCid() != null) {
                conv.setDisplayName(partner.getCid());
            }
        }
        
        conversationsDb.put(conv.getId(), conv);
        
        final Conversation finalConv = conv;
        mainHandler.post(() -> {
            for (ImListener l : listeners) l.onConversationUpdated(finalConv);
        });
    }
    
    // ========== Query Methods ==========
    
    /**
     * Get all conversations sorted by last active.
     */
    /** One stored message by id — a reply's quote whose original is not on screen. */
    public ImMessage getMessageById(String messageId) {
        if (messageId == null || messagesDb == null) return null;
        ImMessage m = messagesDb.get(messageId);
        // Deleted here: a quote of it reads as one whose original is not on this device.
        return m != null && Boolean.TRUE.equals(m.getDeleted()) ? null : m;
    }

    public List<Conversation> getConversations() {
        if (conversationsDb == null) {
            TimberLogger.e(TAG, "Cannot load conversations: conversationsDb is not initialized");
            return new ArrayList<>();
        }
        List<Conversation> convs = new ArrayList<>(conversationsDb.getAll().values());
        Collections.sort(convs, (a, b) -> {
            Long aTime = a.getLastActiveAt() != null ? a.getLastActiveAt() : 0L;
            Long bTime = b.getLastActiveAt() != null ? b.getLastActiveAt() : 0L;
            return bTime.compareTo(aTime);
        });
        return convs;
    }
    
    /**
     * Get messages for a conversation using indexed lookup.
     */
    public List<ImMessage> getMessages(ImType type, String targetId, int limit,
                                        Long sinceTimestamp, Long beforeTimestamp) {
        String convKey = conversationIndexKey(type, targetId);
        long indexSize = messagesDb.getListSize(convKey);
        if (indexSize <= 0) {
            return new ArrayList<>();
        }
        
        List<String> index = messagesDb.getAllFromList(convKey);
        if (index == null || index.isEmpty()) {
            return new ArrayList<>();
        }
        
        List<ImMessage> result = new ArrayList<>();
        
        for (int i = index.size() - 1; i >= 0; i--) {
            String msgId = index.get(i);
            ImMessage msg = messagesDb.get(msgId);
            if (msg == null) continue;
            if (msg.getContentType() == ContentType.RECEIPT) continue;
            
            Long ts = msg.getTimestamp();
            if (ts == null) ts = 0L;
            
            if (sinceTimestamp != null && ts < sinceTimestamp) continue;
            if (beforeTimestamp != null && ts >= beforeTimestamp) continue;
            
            result.add(msg);
            
            if (limit > 0 && result.size() >= limit) break;
        }
        
        return result;
    }
    
    /**
     * Get unread count for a conversation.
     */
    public int getUnreadCount(ImType type, String targetId) {
        String convId = type.name() + "_" + targetId;
        Conversation conv = conversationsDb.get(convId);
        return conv != null && conv.getUnreadCount() != null ? conv.getUnreadCount() : 0;
    }
    
    /**
     * Get total unread count.
     */
    public int getTotalUnreadCount() {
        int total = 0;
        for (Conversation conv : conversationsDb.getAll().values()) {
            if (conv.getUnreadCount() != null) {
                total += conv.getUnreadCount();
            }
        }
        return total;
    }
    
    /**
     * Get total unread count for a specific ImType.
     */
    public int getUnreadCountByType(ImType type) {
        int total = 0;
        for (Conversation conv : conversationsDb.getAll().values()) {
            if (conv.getType() == type && conv.getUnreadCount() != null) {
                total += conv.getUnreadCount();
            }
        }
        return total;
    }

    /**
     * Mark conversation as read.
     */
    public void markConversationAsRead(ImType type, String targetId) {
        executor.execute(() -> markConversationAsReadNow(type, targetId));
    }

    /**
     * Mark every conversation of one type as read — the thread list's "Mark all read".
     * {@code onDone} runs on the main thread once all are done, so the list can redraw.
     */
    public void markAllConversationsAsRead(ImType type, Runnable onDone) {
        executor.execute(() -> {
            for (Conversation conv : conversationsDb.getAll().values()) {
                if (conv.getType() != type || conv.getTargetId() == null) continue;
                markConversationAsReadNow(type, conv.getTargetId());
            }
            if (onDone != null) mainHandler.post(onDone);
        });
    }

    private void markConversationAsReadNow(ImType type, String targetId) {
        String convId = type.name() + "_" + targetId;
        Conversation conv = conversationsDb.get(convId);
        if (conv != null) {
            conv.markAsRead();
            conversationsDb.put(conv.getId(), conv);
        }
        
        // Fix 2: Iterate index directly instead of capped getMessages(100)
        String convKey = conversationIndexKey(type, targetId);
        List<String> index = messagesDb.getAllFromList(convKey);
        if (index != null) {
            for (int i = index.size() - 1; i >= 0; i--) {
                ImMessage msg = messagesDb.get(index.get(i));
                if (msg == null) continue;
                // Our own messages are never unread, and the newest one is often ours — a
                // reply. Stopping there left everything above it unread for good, and an
                // @mention in it counted as new forever. Stop at the first incoming one
                // already read instead.
                if (msg.isOutgoing(liveFid)) continue;
                if (msg.getUnread() == null || !msg.getUnread()) break;
                msg.setUnread(false);
                messagesDb.put(msg.getId(), msg);
                if (type == ImType.P2P && !msg.isOutgoing(liveFid)) {
                    p2pHandler.markAsRead(msg);
                }
            }
        }
    }
    
    // ========== Accessor Methods ==========
    
    public P2pHandler getP2pHandler() { return p2pHandler; }
    public SquareHandler getSquareHandler() { return squareHandler; }
    public TeamHandler getTeamHandler() { return teamHandler; }
    public RoomHandler getRoomHandler() { return roomHandler; }
    
    public SymkeyStore getSymkeyStore() { return symkeyStore; }

    /** The symkey questions this device has outstanding -- §4. */
    public KeyAskStore getKeyAskStore() { return keyAskStore; }

    /** Every symkey this device has given out or taken in -- FIMP §9.7. */
    public KeyLedger getKeyLedger() { return keyLedger; }
    public ContactPolicy getContactPolicy() { return contactPolicy; }
    public MessageQueue getMessageQueue() { return messageQueue; }
    public LocalDB<Conversation> getConversationsDb() { return conversationsDb; }
    
    public String getLiveFid() { return liveFid; }
    
    // ========== Convenience Methods ==========
    
    public Square getSquare(String squareId) {
        return squareHandler.getSquare(squareId);
    }
    
    public Team getTeam(String teamId) {
        return teamHandler.getTeam(teamId);
    }
    
    public Room getRoom(String roomId) {
        return roomHandler.getRoom(roomId);
    }
    
    public List<Room> getAllRooms() {
        return roomHandler.getAllRooms();
    }
    
    public Room createRoom(String name, String desc) {
        Room room = roomHandler.createRoom(name, desc);
        if (room != null) {
            ensureRoomConversation(room);
        }
        return room;
    }

    public Room createRoom(String name, String desc, java.util.List<String> memberFids,
                           java.util.Map<String, String> home) {
        Room room = roomHandler.createRoom(name, desc, memberFids, home);
        if (room != null) {
            ensureRoomConversation(room);
            refreshDockRegistry();
        }
        return room;
    }

    private void ensureRoomConversation(Room room) {
        if (room == null || room.getId() == null) return;
        String convId = ImType.ROOM.name() + "_" + room.getId();
        Conversation conv = conversationsDb.get(convId);
        if (conv == null) {
            conv = new Conversation();
            conv.setId(convId);
            conv.setType(ImType.ROOM);
            conv.setTargetId(room.getId());
            conv.setCreatedAt(System.currentTimeMillis());
        }
        conv.setDisplayName(room.getName());
        if (room.getOwner() != null) {
            conv.setAvatarDid(room.getOwner());
        }
        conv.setMemberNum((long) room.getMemberCount());
        conv.setLastActiveAt(System.currentTimeMillis());
        conversationsDb.put(convId, conv);

        final Conversation finalConv = conv;
        mainHandler.post(() -> {
            for (ImListener l : listeners) l.onConversationUpdated(finalConv);
        });
    }

    public boolean updateRoom(String roomId, String name, String desc) {
        return roomHandler.updateRoom(roomId, name, desc);
    }

    public boolean updateRoom(String roomId, String name, String desc,
                              java.util.Map<String, String> home) {
        boolean result = roomHandler.updateRoom(roomId, name, desc, home);
        if (result && home != null) {
            refreshDockRegistry();
        }
        return result;
    }

    public boolean addRoomMember(String roomId, String memberFid) {
        return roomHandler.addMember(roomId, memberFid);
    }

    public int addRoomMembers(String roomId, java.util.List<String> memberFids) {
        return roomHandler.addMembers(roomId, memberFids);
    }

    public boolean removeRoomMember(String roomId, String memberFid) {
        return roomHandler.removeMember(roomId, memberFid);
    }

    public boolean shareRoomInfo(String roomId, String targetFid) {
        return roomHandler.shareRoomInfo(roomId, targetFid);
    }

    public void shareRoomInfoToAll(String roomId) {
        roomHandler.shareRoomInfoToAll(roomId);
    }

    /**
     * Share room info to multiple selected members (owner only).
     * @return number of members successfully shared with
     */
    public int shareRoomInfoToMembers(String roomId, List<String> targetFids) {
        if (roomHandler == null || targetFids == null) return 0;
        int count = 0;
        for (String fid : targetFids) {
            if (roomHandler.shareRoomInfo(roomId, fid)) {
                count++;
            }
        }
        return count;
    }

    /**
     * Share symkey to multiple selected members (owner only).
     * @return number of members successfully shared with
     */
    public int shareRoomSymkeyToMembers(String roomId, List<String> targetFids) {
        if (roomHandler == null) return 0;
        return roomHandler.shareSymkeyToMembers(roomId, targetFids);
    }

    /**
     * Send room info requests to specific members (for manual "Ask Room Info" flow).
     */
    public void requestRoomInfoFromMembers(String entityId, List<String> targetFids) {
        if (entityId == null || targetFids == null || targetFids.isEmpty()) return;
        if (fapiClient == null) return;

        executor.execute(() -> {
            int sent = 0;
            List<String> unreachable = new ArrayList<>();

            for (String targetFid : targetFids) {
                // Our own FID is a legitimate target: another device of this
                // identity may hold the room info this one is missing.
                if (!hasReachableChannels(targetFid)) {
                    TimberLogger.w(TAG, "Member %s has no reachable channels, skipping room info request", targetFid);
                    unreachable.add(targetFid);
                    continue;
                }

                if (keyAskStore != null && keyAskStore.onCooldown(
                        KeyAskStore.Kind.ROOM_INFO, entityId, KeyAskStore.CURRENT, targetFid)) {
                    TimberLogger.d(TAG, "Room info request for %s to %s on cooldown, skipping", entityId, targetFid);
                    continue;
                }

                String nonce = generateSymkeyNonce();
                ImMessage request = ImMessage.createRequest(
                        ImType.P2P, liveFid, targetFid,
                        RequestType.ROOM_INFO,
                        entityId
                );
                request.setRequestId(nonce);
                request.setId(nonce);  // answered by id per spec; see sendSymkeyRequest

                // Recorded before the send, for the reason in sendSymkeyRequest: a room's
                // details answer carries a key, so the same acceptance rule reads this.
                if (keyAskStore != null) {
                    keyAskStore.recordAsk(KeyAskStore.Kind.ROOM_INFO, entityId,
                            KeyAskStore.CURRENT, targetFid, nonce);
                }

                MessageQueue.SendResult result = p2pHandler.send(request);
                if (result == MessageQueue.SendResult.SUCCESS) {
                    TimberLogger.i(TAG, "Sent room info request for %s to member %s (nonce=%s)", entityId, targetFid, nonce);
                    sent++;
                } else {
                    TimberLogger.w(TAG, "Failed to send room info request to %s: %s", targetFid, result);
                }
            }

            if (!unreachable.isEmpty()) {
                String msg = context.getString(R.string.members_no_reachable_channels, unreachable.size());
                mainHandler.post(() -> {
                    for (ImListener l : listeners) l.onError(msg);
                });
            }
        });
    }

    public boolean closeRoom(String roomId) {
        return roomHandler.closeRoom(roomId);
    }

    public boolean leaveRoom(String roomId) {
        return roomHandler.leaveRoom(roomId);
    }

    public boolean isPeerOnline(String fid) {
        return p2pHandler.isPeerOnline(fid);
    }
    
    public Boolean isPeerOnlineOrNull(String fid) {
        return p2pHandler.isPeerOnlineOrNull(fid);
    }
    
    private static final long PING_TIMEOUT_MS = 5000;
    
    public void pingPeer(String fid) {
        if (fudpNode == null || fid == null) return;
        executor.execute(() -> {
            try {
                fudpNode.pingAwaitPong(fid, false, PING_TIMEOUT_MS)
                        .whenComplete((pong, ex) -> {
                            if (ex != null) {
                                TimberLogger.d(TAG, "Ping timeout/failed for %s: %s", fid, ex.getMessage());
                                notifyPresenceChanged(fid, false);
                            }
                        });
                TimberLogger.d(TAG, "Ping sent to %s for presence check", fid);
            } catch (Exception e) {
                TimberLogger.d(TAG, "Ping failed for %s: %s", fid, e.getMessage());
                notifyPresenceChanged(fid, false);
            }
        });
    }
    
    /**
     * Trigger an immediate fetch of new messages.
     * Uses the auto-fetch scheduler to fetch from all registered DOCKs.
     * For backward compat, also supports fetching for specific type/target.
     */
    public void fetchNewMessages(ImType type, String targetId, Long since) {
        if (dockScheduler != null && dockScheduler.isRunning()) {
            dockScheduler.fetchNow();
        } else {
            executor.execute(() -> {
                List<ImMessage> messages = switch (type) {
                    case SQUARE -> squareHandler.fetchSquareMessages(targetId, since);
                    case TEAM -> teamHandler.fetchTeamMessages(targetId, since);
                    case ROOM -> roomHandler.fetchRoomMessages(targetId, since);
                    default -> null;
                };
                
                if (messages != null) {
                    for (ImMessage msg : messages) {
                        // Left for the scheduler, which knows their DOCK and time.
                        if (msg.getContentType() == ContentType.GAME || isGameNotice(msg)) continue;
                        if (inboundGuard != null
                                && !inboundGuard.admit(msg, Collections.singletonList(targetId))) {
                            continue;
                        }
                        messagesDb.put(msg.getId(), msg);
                        updateConversation(msg);
                    }
                }
            });
        }
    }
    
    // ========== Talk Partner Methods ==========
    
    public void addTalkPartner(TalkPartner partner) {
        if (partner == null || partner.getFid() == null) return;
        talkPartnersDb.put(partner.getFid(), partner);
        contactPolicy.addToWhitelist(partner.getFid());
        if (dockRegistry != null && fapiClient != null) {
            dockRegistry.registerTalkPartner(partner, fapiClient);
        }
    }
    
    public TalkPartner getTalkPartner(String fid) {
        if (fid == null) return null;
        return talkPartnersDb.get(fid);
    }
    
    public List<TalkPartner> getAllTalkPartners() {
        List<TalkPartner> partners = new ArrayList<>(talkPartnersDb.getAll().values());
        Collections.sort(partners, (a, b) -> {
            Long aTime = a.getLastTalkedAt() != null ? a.getLastTalkedAt() : a.getAddedAt() != null ? a.getAddedAt() : 0L;
            Long bTime = b.getLastTalkedAt() != null ? b.getLastTalkedAt() : b.getAddedAt() != null ? b.getAddedAt() : 0L;
            return bTime.compareTo(aTime);
        });
        return partners;
    }
    
    public void removeTalkPartner(String fid) {
        if (fid == null) return;
        talkPartnersDb.remove(fid);
        if (dockRegistry != null) {
            dockRegistry.unregister("p2p", fid);
        }
    }
    
    public void updateTalkPartnerHome(String fid, Map<String, String> home) {
        if (fid == null) return;
        TalkPartner partner = talkPartnersDb.get(fid);
        if (partner != null) {
            partner.setHome(home);
            talkPartnersDb.put(partner.getFid(), partner);
        }
    }
    
    public FudpNode getFudpNode() { return fudpNode; }
    public FapiClient getFapiClient() { return fapiClient; }
    public DockServiceRegistry getDockRegistry() { return dockRegistry; }

    /**
     * The DOCKs a home tile depends on: my own for {@code "p2p_self"} (Talk), or every
     * DOCK registered for {@code "square"}, {@code "team"} or {@code "room"}.
     */
    public java.util.Set<String> getDockUrlsForTile(String entityType) {
        java.util.Set<String> urls = new java.util.HashSet<>();
        if ("p2p_self".equals(entityType)) {
            String own = dockScheduler != null ? dockScheduler.getOwnDockUrl() : null;
            if (own != null) urls.add(own);
            return urls;
        }
        if (dockRegistry == null) return urls;
        for (java.util.List<DockServiceRegistry.DockEntry> entries : dockRegistry.getEntriesByDockUrl().values()) {
            for (DockServiceRegistry.DockEntry e : entries) {
                if (entityType.equals(e.entityType)) urls.add(e.dockUrl);
            }
        }
        return urls;
    }
    public DockFetchScheduler getDockScheduler() { return dockScheduler; }

    /**
     * Retry failed DOCKs for a given entity type (team, square, room).
     * Called from group list activities when the user opens them.
     * Runs on background thread. Callback is invoked on the calling thread.
     *
     * @param entityType "team", "square", or "room"
     * @param callback   optional callback with reconnected DOCK URLs
     */
    public void retryFailedDocks(String entityType, RetryCallback callback) {
        if (dockRegistry == null) return;
        executor.execute(() -> {
            Set<String> reconnected = dockRegistry.retryFailedDocksForType(entityType);
            if (!reconnected.isEmpty() && dockScheduler != null) {
                // Trigger immediate fetch for reconnected DOCKs
                dockScheduler.fetchNow();
            }
            if (callback != null) {
                callback.onRetryComplete(reconnected);
            }
        });
    }

    /**
     * The DOCK a chat's messages arrive in: my own for P2P, the group's for a
     * Square, Team or Room. Null if none is registered.
     */
    public String getChatDockUrl(ImType imType, String targetId) {
        if (dockRegistry == null || imType == null) return null;
        return switch (imType) {
            case P2P -> dockRegistry.getDockUrl("p2p_self", liveFid);
            case SQUARE -> dockRegistry.getDockUrl(SQUARE, targetId);
            case TEAM -> dockRegistry.getDockUrl(TEAM, targetId);
            case ROOM -> dockRegistry.getDockUrl(ROOM, targetId);
            default -> null;
        };
    }

    public boolean isDockFailed(String dockUrl) {
        return dockRegistry != null && dockRegistry.isFailed(dockUrl);
    }

    /**
     * Reconnect one DOCK now, skipping its retry cooldown, and fetch from it if
     * that worked. {@code done} gets whether the connection came up, on a
     * background thread; the fetch's own outcome arrives as
     * {@link ImListener#onDockReachability}.
     */
    public void retryDockNow(String dockUrl, java.util.function.Consumer<Boolean> done) {
        if (dockRegistry == null || dockUrl == null) {
            if (done != null) done.accept(false);
            return;
        }
        executor.execute(() -> {
            dockRegistry.resetRetryCooldown(dockUrl);
            if (dockScheduler != null) dockScheduler.clearPaymentBlock(dockUrl);
            boolean up = dockRegistry.recoverDock(dockUrl) != null;
            if (up && dockScheduler != null) dockScheduler.fetchNow();
            if (done != null) done.accept(up);
        });
    }

    /**
     * Check if any DOCK serving the given entity type is failed.
     */
    public boolean hasFailedDocks(String entityType) {
        if (dockRegistry == null) return false;
        for (List<DockServiceRegistry.DockEntry> entries : dockRegistry.getEntriesByDockUrl().values()) {
            for (DockServiceRegistry.DockEntry entry : entries) {
                if (entry.entityType.equals(entityType) && dockRegistry.isFailed(entry.dockUrl)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Get entity IDs (target IDs) whose DOCK service is unavailable for the given type.
     */
    public Set<String> getUnavailableTargetIds(String entityType) {
        Set<String> result = new java.util.HashSet<>();
        if (dockRegistry == null) return result;
        for (List<DockServiceRegistry.DockEntry> entries : dockRegistry.getEntriesByDockUrl().values()) {
            for (DockServiceRegistry.DockEntry entry : entries) {
                if (entry.entityType.equals(entityType) && dockRegistry.isFailed(entry.dockUrl)) {
                    result.add(entry.entityId);
                }
            }
        }
        return result;
    }

    public interface RetryCallback {
        void onRetryComplete(Set<String> reconnectedDockUrls);
    }
    public DockItemRouter getDockRouter() { return dockRouter; }
    
    /**
     * Called when the app returns to the foreground. After a long sleep the FUDP
     * connections to DOCK servers may have died, leaving those docks marked failed.
     * Reset the per-dock retry cooldowns and trigger an immediate fetch so they
     * reconnect right away instead of waiting out the cooldown + next scheduled cycle.
     */
    public void onAppForeground() {
        if (dockRegistry == null || dockScheduler == null) return;
        if (!dockScheduler.isRunning()) return;
        if (dockRegistry.getFailedDocks().isEmpty()) return;
        TimberLogger.i(TAG, "App foregrounded with %d failed DOCK(s), forcing reconnect",
                dockRegistry.getFailedDocks().size());
        dockRegistry.resetRetryCooldowns();
        dockScheduler.fetchNow();
    }

    /** Whether an activity of this app is on screen; the application tells us. */
    private static volatile boolean appInFront = true;

    public static boolean isAppInFront() {
        return appInFront;
    }

    /** The app came to the front or went behind: check the DOCKs at the matching pace. */
    public void setAppInFront(boolean inFront) {
        appInFront = inFront;
        applyDockIntervals();
    }

    /**
     * How often to check each DOCK (VOICE_SPEC §6.3, Decision 22): the user's
     * level, in front or behind; behind, only as often as the process is kept
     * alive to, which <i>Available for calls</i> does.
     */
    public void applyDockIntervals() {
        applyMapPresence();
        DockFetchScheduler s = dockScheduler;
        if (s == null) return;
        com.fc.freer.im.dock.DockCheckLevel level = com.fc.freer.im.dock.DockCheckLevel.get(context);
        if (appInFront) {
            s.setIntervals(level.ownForegroundMs, level.groupsForegroundMs);
        } else if (com.fc.freer.call.CallManager.getInstance(context).availableForCalls()) {
            s.setIntervals(level.ownBackgroundMs, level.groupsBackgroundMs);
        } else {
            long every = com.fc.freer.im.dock.DockCheckLevel.UNKEPT_BACKGROUND_MS;
            s.setIntervals(every, every);
        }
    }

    /**
     * Keep this device in its home.ROAD MAP on the same terms as the DOCK pace:
     * in front, or behind while <i>Available for calls</i> keeps the process
     * alive. {@link MapPresence} does nothing without a home.ROAD.
     */
    private void applyMapPresence() {
        MapPresence p = mapPresence;
        if (p == null) return;
        p.setWanted(appInFront || com.fc.freer.call.CallManager.getInstance(context).availableForCalls());
    }

    /** The live FID's home.ROAD may have changed. */
    public void refreshMapPresence() {
        MapPresence p = mapPresence;
        if (p == null) return;
        p.refresh();
        applyMapPresence();
    }

    /**
     * Set the fetch layer for the dock scheduler.
     * Call ACTIVE when user is in a chat, NORMAL when app is open, BACKGROUND when backgrounded.
     */
    public void setDockFetchLayer(DockFetchScheduler.FetchLayer layer) {
        if (dockScheduler != null) {
            dockScheduler.setLayer(layer);
        }
    }

    /**
     * Mark the dock(s) serving a specific conversation as priority (3s fetch interval).
     * Call when the user enters a chat that uses DOCK delivery.
     */
    public void setActiveChatDock(ImType imType, String targetId) {
        activeChatId = targetId;
        if (dockRegistry == null || dockScheduler == null) return;

        if (imType == ImType.P2P) {
            // P2P messages arrive only in the user's own DOCK; the partner's
            // DOCK is used for sending (direct put), never for fetching.
            setDockPriorityIfRegistered("p2p_self", liveFid);
        } else {
            String entityType = switch (imType) {
                case SQUARE -> SQUARE;
                case TEAM -> TEAM;
                case ROOM -> ROOM;
                default -> null;
            };
            if (entityType != null) {
                setDockPriorityIfRegistered(entityType, targetId);
                // What arrives 1:1 about a group chat -- meeting invitations, key shares and
                // key requests -- lands in my own DOCK, which may be another server (§3.3).
                setDockPriorityIfRegistered("p2p_self", liveFid);
            }
        }
    }

    /** The Room or Team of the meeting running on this device, whose DOCKs stay hot; null if none. */
    private volatile String[] meetingDocks;

    /**
     * Keep a meeting's DOCKs fetched every few seconds for as long as it runs,
     * whatever screen is open: the entity's, for its cards, and my own, for
     * key requests and shares after a rotation (§4.5). Null ends it.
     */
    public void setMeetingDocks(String entityType, String entityId) {
        meetingDocks = entityType == null ? null : new String[]{entityType, entityId};
        if (meetingDocks != null && dockScheduler != null) applyMeetingDocks();
    }

    private void applyMeetingDocks() {
        String[] m = meetingDocks;
        if (m == null || dockRegistry == null) return;
        setDockPriorityIfRegistered("TEAM".equals(m[0]) ? TEAM : ROOM, m[1]);
        setDockPriorityIfRegistered("p2p_self", liveFid);
    }

    private void setDockPriorityIfRegistered(String entityType, String entityId) {
        String dockUrl = dockRegistry.getDockUrl(entityType, entityId);
        if (dockUrl != null) {
            dockScheduler.setPriorityDock(dockUrl);
        }
    }

    /**
     * Clear all priority docks. Call when the user leaves the chat.
     */
    public void clearActiveChatDock() {
        activeChatId = null;
        if (dockScheduler != null) {
            dockScheduler.clearPriorityDock();
            applyMeetingDocks(); // a meeting still running keeps its own
        }
    }
    
    /**
     * Refresh DOCK registrations (e.g. after adding/removing a talk partner, room, team, or group).
     */
    public void refreshDockRegistry() {
        if (dockRegistry == null || fapiClient == null) return;
        executor.execute(() -> {
            dockRegistry.refreshAll(
                    getAllTalkPartners(),
                    roomHandler.getAllRooms(),
                    teamHandler.getAllTeams(),
                    squareHandler.getAllSquares(),
                    fapiClient
            );
            routeKeptGameItems();
            TimberLogger.d(TAG, "DOCK registry refreshed: %d entries", dockRegistry.size());
        });
    }
    
    public void deleteConversation(String conversationId) {
        if (conversationId == null) return;
        conversationsDb.remove(conversationId);
    }

    public void deleteConversationWithMessages(ImType type, String targetId) {
        if (type == null || targetId == null) return;

        String convId = type.name() + "_" + targetId;
        conversationsDb.remove(convId);

        String convKey = conversationIndexKey(type, targetId);
        List<String> msgIds = messagesDb.getAllFromList(convKey);
        if (msgIds != null) {
            for (String msgId : msgIds) {
                messagesDb.remove(msgId);
            }
        }
        if (messagesDb.getListNames().contains(convKey)) {
            messagesDb.clearList(convKey);
        }

        if (gameBoard != null && hasGameChats(type)) {
            String chat = com.fc.freer.game.GameBoard.chatKey(type, targetId);
            gameBoard.forget(chat);
            heldGames.forget(chat);
        }

        // The ledger goes with the conversation and only with it: keeping a map of who could
        // read a chat that has been erased is its own disclosure (FIMP §9.7). The outstanding
        // asks go too -- there is nothing left for an answer to fill.
        if (type == ImType.TEAM || type == ImType.ROOM) {
            if (keyLedger != null) keyLedger.forget(targetId);
            if (keyAskStore != null) keyAskStore.giveUpAll(targetId);
        }
    }

    // ========== Conversation Index ==========
    
    private String conversationIndexKey(ImType type, String targetId) {
        return "idx_" + type.name() + "_" + targetId;
    }
    
    private void addToConversationIndex(ImMessage message) {
        if (message == null || message.getId() == null) return;
        
        String resolvedTarget;
        if (message.getType() == ImType.P2P) {
            resolvedTarget = message.getConversationPartnerId(liveFid);
        } else {
            resolvedTarget = message.getTargetId();
        }
        
        String key = conversationIndexKey(message.getType(), resolvedTarget);
        
        if (!messagesDb.getListNames().contains(key)) {
            messagesDb.createList(key, String.class);
        }
        
        List<String> existing = messagesDb.getAllFromList(key);
        if (existing == null || !existing.contains(message.getId())) {
            messagesDb.addToList(key, message.getId());
        }
    }
    
    // ========== Edit / withdraw (MessageAmend) ==========
    //
    // An EDIT or withdraw (ContentType.DELETE) is stored under its own id, never
    // in a conversation index: it is not a row, it changes one. Seen ids dedupe
    // re-delivery and the echo of our own group sends. One that arrives before
    // its original waits in a per-original list; a sealed EDIT waits per entity
    // for its symkey. A sealed withdraw needs no content, so it never waits.

    private static String amendPendingKey(String originalId) {
        return "amend_pending_" + originalId;
    }

    private static String amendSealedKey(String entityId) {
        return "amend_sealed_" + entityId;
    }

    private void addToIdList(String key, String id) {
        if (!messagesDb.getListNames().contains(key)) {
            messagesDb.createList(key, String.class);
        }
        List<String> existing = messagesDb.getAllFromList(key);
        if (existing == null || !existing.contains(id)) {
            messagesDb.addToList(key, id);
        }
    }

    private List<String> takeIdList(String key) {
        if (!messagesDb.getListNames().contains(key)) return new ArrayList<>();
        List<String> ids = messagesDb.getAllFromList(key);
        messagesDb.clearList(key);
        return ids != null ? new ArrayList<>(ids) : new ArrayList<>();
    }

    /** An incoming EDIT or withdraw, already decoded and signature-checked. Executor thread. */
    private void handleAmend(ImMessage op) {
        String originalId = MessageAmend.targetOf(op);
        if (originalId == null || op.getId() == null) return;
        if (op.getType() == ImType.P2P && op.getSenderId() != null
                && contactPolicy != null && contactPolicy.isBlacklisted(op.getSenderId())) {
            return;
        }
        if (messagesDb.get(op.getId()) != null) {
            TimberLogger.d(TAG, "Amendment %s already seen", op.getId());
            return;
        }
        messagesDb.put(op.getId(), op);

        if (op.getContentType() == ContentType.EDIT && isUnopened(op)) {
            addToIdList(amendSealedKey(op.getTargetId()), op.getId());
            TimberLogger.d(TAG, "Edit %s held until its symkey arrives", op.getId());
            return;
        }
        routeAmend(op);
    }

    /** Whether a message's text is not readable yet (sealed, awaiting its key). */
    private static boolean isUnopened(ImMessage m) {
        return m.getContent() == null ? m.getBody() != null : SealedRow.isPlaceholder(m.getContent());
    }

    /** Apply an opened amendment to its original, or park it until the original arrives. */
    private void routeAmend(ImMessage op) {
        String originalId = MessageAmend.targetOf(op);
        ImMessage original = messagesDb.get(originalId);
        boolean waitForText = op.getContentType() == ContentType.EDIT
                && original != null && isUnopened(original);
        // Deleted on this device: an edit must not bring its words back.
        if (original != null && Boolean.TRUE.equals(original.getDeleted())) return;
        if (original == null || waitForText) {
            addToIdList(amendPendingKey(originalId), op.getId());
            TimberLogger.d(TAG, "Amendment %s waits for %s", op.getId(), originalId);
            return;
        }
        if (applyAmend(original, op)) {
            messagesDb.put(original.getId(), original);
            amended(original);
        }
    }

    private boolean applyAmend(ImMessage original, ImMessage op) {
        MessageAmend.Outcome outcome = MessageAmend.apply(original, op);
        if (outcome == MessageAmend.Outcome.REJECTED) {
            TimberLogger.w(TAG, "Rejected %s %s of %s from %s", op.getContentType(), op.getId(),
                    original.getId(), op.getSenderId());
        }
        return outcome == MessageAmend.Outcome.APPLIED;
    }

    /**
     * Apply what has been waiting for {@code original}, in place. The caller
     * persists it. With {@code notify}, also redraws it (the caller is not about
     * to announce it as a new message itself).
     */
    private void applyPendingAmends(ImMessage original, boolean notify) {
        if (original == null || original.getId() == null || messagesDb == null) return;
        String key = amendPendingKey(original.getId());
        if (!messagesDb.getListNames().contains(key)) return;
        if (isUnopened(original)) {
            // Only a withdraw can land on a sealed original; edits keep waiting for its text.
            List<String> keep = new ArrayList<>();
            boolean changed = false;
            for (String id : takeIdList(key)) {
                ImMessage op = messagesDb.get(id);
                if (op == null) continue;
                if (op.getContentType() == ContentType.DELETE) changed |= applyAmend(original, op);
                else keep.add(id);
            }
            if (!original.isWithdrawn()) for (String id : keep) addToIdList(key, id);
            if (changed && notify) {
                messagesDb.put(original.getId(), original);
                amended(original);
            }
            return;
        }
        boolean changed = false;
        for (String id : takeIdList(key)) {
            ImMessage op = messagesDb.get(id);
            if (op != null) changed |= applyAmend(original, op);
        }
        if (changed && notify) {
            messagesDb.put(original.getId(), original);
            amended(original);
        }
    }

    /** Sealed edits for this entity whose key may have just arrived. */
    private void redecryptSealedEdits(String entityId, ImType entityType) {
        String key = amendSealedKey(entityId);
        if (!messagesDb.getListNames().contains(key)) return;
        List<String> still = new ArrayList<>();
        for (String id : takeIdList(key)) {
            ImMessage op = messagesDb.get(id);
            if (op == null || op.getBody() == null) continue;
            Long version = op.getSymkeyVersion();
            boolean opened = false;
            try {
                for (byte[] symkey : symkeyStore.getSymkeys(entityId, version != null ? version : 1L)) {
                    if (ImMessageBody.openWithSymkey(op, symkey)) {
                        op.setBody(null);
                        messagesDb.put(op.getId(), op);
                        opened = true;
                        break;
                    }
                }
            } catch (Exception e) {
                TimberLogger.w(TAG, "Re-decrypt of edit %s failed: %s", id, e.getMessage());
            }
            if (opened) routeAmend(op);
            else still.add(id);
        }
        for (String id : still) addToIdList(key, id);
    }

    /** Persisted already; refresh the preview if it shows this message, and redraw it. */
    private void amended(ImMessage original) {
        if (original.getType() != null && original.getStatus() != MessageStatus.QUARANTINED) {
            String convId = original.getType().name() + "_" +
                    (original.getType() == ImType.P2P
                            ? original.getConversationPartnerId(liveFid)
                            : original.getTargetId());
            Conversation conv = conversationsDb.get(convId);
            if (conv != null && original.getId().equals(conv.getLastMessageId())) {
                conv.updateWithMessage(original);
                conversationsDb.put(conv.getId(), conv);
                mainHandler.post(() -> {
                    for (ImListener l : listeners) l.onConversationUpdated(conv);
                });
            }
        }
        mainHandler.post(() -> {
            for (ImListener l : listeners) l.onMessageAmended(original);
        });
    }

    /** Result of an edit or withdraw, on the main thread. */
    public interface AmendCallback {
        /** @param error null on success, else a message fit for the user */
        void onResult(String error);
    }

    /** Whether the UI should offer Edit/Withdraw on this message right now. */
    public boolean canAmend(ImMessage message) {
        return MessageAmend.canAmend(message, liveFid, System.currentTimeMillis());
    }

    /**
     * Replace the text of a message we sent, within {@link MessageAmend#WINDOW_MS}.
     * Applied here at once; the EDIT then goes out through the normal queue.
     */
    public void editMessage(ImMessage message, String newText, AmendCallback callback) {
        executor.execute(() -> {
            String error = null;
            ImMessage original = message != null && message.getId() != null
                    ? messagesDb.get(message.getId()) : null;
            long now = System.currentTimeMillis();
            String text = newText != null ? newText.trim() : "";
            if (original == null || !MessageAmend.canAmend(original, liveFid, now)
                    || !MessageAmend.isEditable(original)) {
                error = context.getString(R.string.im_amend_too_late);
            } else if (text.isEmpty()) {
                error = context.getString(R.string.im_edit_empty);
            } else if (!text.equals(original.getContent())) {
                ImMessage op = MessageAmend.createEdit(original, text, now);
                sendAmend(original, op);
            }
            reply(callback, error);
        });
    }

    /**
     * Withdraw a message we sent, within {@link MessageAmend#WINDOW_MS}: delete
     * its DOCK item where we own it, then tell the recipients' apps to remove it.
     */
    public void withdrawMessage(ImMessage message, AmendCallback callback) {
        executor.execute(() -> {
            ImMessage original = message != null && message.getId() != null
                    ? messagesDb.get(message.getId()) : null;
            if (original == null || !MessageAmend.canAmend(original, liveFid, System.currentTimeMillis())) {
                reply(callback, context.getString(R.string.im_amend_too_late));
                return;
            }
            String dockUrl = original.getDockUrl();
            String dockId = original.getDockId();
            com.fc.freer.im.handler.BaseHandler handler = handlerFor(original.getType());
            // dock.delete is a network round trip (maybe a fresh connection), so it
            // runs off the IM executor, which everything else is queued behind.
            new Thread(() -> {
                if (handler != null && dockUrl != null && dockId != null) {
                    boolean gone = handler.deleteDockItem(dockUrl, dockId);
                    TimberLogger.i(TAG, "Withdraw %s: DOCK item %s %s", original.getId(), dockId,
                            gone ? "deleted" : "kept (not ours to delete, or unreachable)");
                }
                executor.execute(() -> {
                    ImMessage fresh = messagesDb.get(original.getId());
                    if (fresh == null || fresh.isWithdrawn()) {
                        reply(callback, null);
                        return;
                    }
                    // The notice is signed now; the window was checked when the user asked.
                    long at = Math.min(System.currentTimeMillis(),
                            fresh.getTimestamp() + MessageAmend.WINDOW_MS);
                    ImMessage op = MessageAmend.createWithdraw(fresh,
                            context.getString(R.string.im_withdraw_fallback), at);
                    sendAmend(fresh, op);
                    reply(callback, null);
                });
            }, "im-withdraw").start();
        });
    }

    /** Apply locally, remember the op (dedupes our own echo), and queue it. Executor thread. */
    private void sendAmend(ImMessage original, ImMessage op) {
        if (fudpNode != null) op.setIdFromLong(fudpNode.generateMessageId());
        if (!op.hasFudpId()) {
            TimberLogger.e(TAG, "No FUDP node: cannot send amendment of %s", original.getId());
            return;
        }
        if (!applyAmend(original, op)) return;
        messagesDb.put(original.getId(), original);
        messagesDb.put(op.getId(), op);
        amended(original);
        messageQueue.enqueue(op);
    }

    private void reply(AmendCallback callback, String error) {
        if (callback != null) mainHandler.post(() -> callback.onResult(error));
    }

    private com.fc.freer.im.handler.BaseHandler handlerFor(ImType type) {
        if (type == null) return null;
        return switch (type) {
            case P2P -> p2pHandler;
            case SQUARE -> squareHandler;
            case TEAM -> teamHandler;
            case ROOM -> roomHandler;
        };
    }

    // ========== System Messages ==========

    private void addSystemMessage(ImType type, String targetId, String text) {
        ImMessage sysMsg = new ImMessage();
        sysMsg.setId(UUID.randomUUID().toString());
        sysMsg.setType(type);
        sysMsg.setSenderId(null);
        sysMsg.setTargetId(targetId);
        sysMsg.setContentType(ContentType.TEXT);
        sysMsg.setContent(text);
        sysMsg.setTimestamp(System.currentTimeMillis());
        sysMsg.setStatus(MessageStatus.DELIVERED);

        messagesDb.put(sysMsg.getId(), sysMsg);
        addToConversationIndex(sysMsg);
        updateConversation(sysMsg);

        mainHandler.post(() -> {
            for (ImListener l : listeners) l.onMessageReceived(sysMsg);
        });
    }

    // ========== History Request / Response ==========

    /**
     * Handle incoming HISTORY-related messages (requests and responses).
     * @return true if the message was handled and should not be processed further
     */
    private boolean handleHistoryMessage(ImMessage message) {
        if (message == null) return false;

        ContentType ct = message.getContentType();

        if (ct == ContentType.REQUEST && message.getRequestType() == RequestType.HISTORY) {
            TimberLogger.i(TAG, "Received history request from %s", message.getSenderId());
            handleHistoryRequest(message);
            return true;
        }

        if (ct == ContentType.HISTORY) {
            TimberLogger.i(TAG, "Received history response from %s", message.getSenderId());
            handleHistoryResponse(message);
            return true;
        }

        return false;
    }

    /** A HISTORY request's content: {"imType","targetId","since","before"}. */
    private static final class HistoryRequestPayload {
        final ImType imType;
        /** The conversation as the <b>asker</b> sees it: a group id, or for P2P the FID they talk to. */
        final String targetId;
        final long since;   // inclusive, ms
        final long before;  // exclusive, ms

        private HistoryRequestPayload(ImType imType, String targetId, long since, long before) {
            this.imType = imType;
            this.targetId = targetId;
            this.since = since;
            this.before = before;
        }

        /** Null for anything that is not a well-formed request. */
        static HistoryRequestPayload parse(String content) {
            if (content == null) return null;
            try {
                @SuppressWarnings("unchecked")
                Map<String, Object> req = JsonUtils.fromJson(content, HashMap.class);
                if (req == null) return null;
                if (!(req.get("imType") instanceof String typeName)
                        || !(req.get("targetId") instanceof String targetId)
                        || targetId.isEmpty()) {
                    return null;
                }
                long since = req.get("since") instanceof Number n ? n.longValue() : 0L;
                long before = req.get("before") instanceof Number n ? n.longValue() : Long.MAX_VALUE;
                if (before <= since) return null;
                return new HistoryRequestPayload(ImType.valueOf(typeName), targetId, since, before);
            } catch (Exception e) {
                return null;
            }
        }
    }

    /**
     * The thread on <b>this</b> device a history request is about, or null when the asker has
     * no claim to it.
     * <p>
     * A P2P request names the conversation as the asker sees it, which is our own FID. Looking
     * that up directly would export our note-to-self thread, so it is turned round to the thread
     * with the asker. A P2P request from somebody else naming any other FID is refused: a chat
     * between us and a third party is not theirs to ask for. A request from our own FID is
     * another device of this identity, which is in every thread we are in, so its target is taken
     * as named.
     */
    private String resolveHistoryThread(HistoryRequestPayload req, String requesterFid) {
        return switch (req.imType) {
            case P2P -> {
                if (requesterFid.equals(liveFid)) yield req.targetId;
                yield liveFid.equals(req.targetId) ? requesterFid : null;
            }
            case TEAM -> teamHandler.isMember(req.targetId, requesterFid) ? req.targetId : null;
            case SQUARE -> squareHandler.isMember(req.targetId, requesterFid) ? req.targetId : null;
            case ROOM -> {
                Room room = roomHandler.getRoom(req.targetId);
                yield room != null && room.isMember(requesterFid) ? req.targetId : null;
            }
        };
    }

    /**
     * Handle an incoming history request. Verifies the asker's claim to the thread and notifies
     * the UI for approval, naming the thread as it is on this device.
     */
    private void handleHistoryRequest(ImMessage requestMsg) {
        String requesterFid = requestMsg.getSenderId();
        String nonce = requestMsg.getRequestId();
        if (requesterFid == null || nonce == null || nonce.isEmpty()) return;

        // Our own request, collected back off our own DOCK on its way to our other device.
        if (requesterFid.equals(liveFid) && historyAskStore != null
                && historyAskStore.get(nonce) != null) {
            return;
        }

        HistoryRequestPayload req = HistoryRequestPayload.parse(requestMsg.getContent());
        if (req == null) {
            TimberLogger.w(TAG, "Unreadable history request from %s", requesterFid);
            return;
        }

        String threadId = resolveHistoryThread(req, requesterFid);
        if (threadId == null) {
            TimberLogger.w(TAG, "History request denied: %s has no part in %s %s",
                    requesterFid, req.imType.name(), req.targetId);
            return;
        }

        if (pendingIssueManager == null) {
            TimberLogger.w(TAG, "Dropping history request from %s: pending issues not ready", requesterFid);
            return;
        }
        // Kept as a pending issue so it outlives this session and reaches the user wherever
        // they are; a redelivery of the same request returns null and is not prompted again.
        PendingIssue issue = pendingIssueManager.addHistoryRequestIssue(requesterFid, nonce,
                req.imType, threadId, req.targetId, req.since, req.before,
                historyThreadName(req.imType, threadId));
        if (issue == null) return;

        mainHandler.post(() -> {
            for (ImListener l : listeners) l.onHistoryRequestReceived(issue);
        });
    }

    /** A group's display name for the issue list; P2P threads are named by the requester. */
    private String historyThreadName(ImType type, String threadId) {
        if (type == ImType.P2P || conversationsDb == null) return null;
        Conversation conv = conversationsDb.get(type.name() + "_" + threadId);
        return conv != null ? conv.getDisplayName() : null;
    }

    /**
     * Handle an incoming history response. Accepted only when it answers a request of ours
     * and comes from the member that request was sent to; then downloads, decrypts, and
     * imports it into the requested thread.
     */
    private void handleHistoryResponse(ImMessage message) {
        String nonce = message.getRequestId();
        HistoryAskStore.HistoryAsk ask = historyAskStore != null ? historyAskStore.get(nonce) : null;
        if (ask == null) {
            TimberLogger.d(TAG, "Ignoring unsolicited history response (nonce=%s)", nonce);
            return;
        }

        String senderFid = message.getSenderId();
        if (senderFid == null || !senderFid.equals(ask.getAskedFid())) {
            // The request stays: the member actually asked may still answer it.
            TimberLogger.w(TAG, "Ignoring history response from %s: request %s was sent to %s",
                    senderFid, nonce, ask.getAskedFid());
            return;
        }

        String hatJson = message.getContent();
        if (hatJson == null || hatJson.isEmpty()) return;

        // Kept before the request is forgotten: fetching the file can fail or be cut short, and
        // an answer dropped then could not be asked for again without bothering the sender.
        HistoryAskStore.ReceivedShare share = HistoryAskStore.ReceivedShare.fromAsk(
                ask, senderFid, hatJson, System.currentTimeMillis());
        historyAskStore.recordReceived(share);
        historyAskStore.remove(nonce);

        executor.execute(() -> tryImportReceivedShare(nonce));
    }

    /** Least time between automatic download attempts for the same answer. */
    private static final long HISTORY_RETRY_GAP_MS = 2 * 60_000L;
    /** How often a DOCK collect may trigger a look for answers still waiting. */
    private static final long HISTORY_RETRY_CHECK_MS = 60_000L;
    private volatile long lastHistoryRetryCheckAt = 0L;

    /**
     * Try again, after a collect, the answers whose download failed and that still have
     * automatic attempts left. Cheap to call often: it looks at most once a minute, and each
     * answer is attempted at most every {@link #HISTORY_RETRY_GAP_MS}.
     */
    private void retryReceivedHistorySharesSoon() {
        long now = System.currentTimeMillis();
        if (historyAskStore == null || now - lastHistoryRetryCheckAt < HISTORY_RETRY_CHECK_MS) return;
        lastHistoryRetryCheckAt = now;
        executor.execute(() -> {
            for (HistoryAskStore.ReceivedShare share : historyAskStore.allReceived()) {
                if (share.waitsForRetry()) continue;
                Long last = share.getLastAttemptAt();
                if (last != null && System.currentTimeMillis() - last < HISTORY_RETRY_GAP_MS) continue;
                tryImportReceivedShare(share.getId());
            }
        });
    }

    /** {@link #importReceivedShare} for automatic attempts, whose failures are already recorded. */
    private void tryImportReceivedShare(String nonce) {
        try {
            importReceivedShare(nonce);
        } catch (Exception ignored) {
            // Counted and logged by importReceivedShare; surfaced once attempts run out.
        }
    }

    /**
     * Retry downloading history whose automatic attempts ran out. The callback runs on the main
     * thread with the number of messages imported, or an error.
     */
    public void retryHistoryImport(String nonce, HistoryShareCallback callback) {
        executor.execute(() -> {
            String error = null;
            int count = 0;
            if (historyAskStore == null || historyAskStore.getReceived(nonce) == null) {
                // Already imported or dismissed elsewhere; nothing left to retry.
                if (pendingIssueManager != null) {
                    pendingIssueManager.resolveHistoryImportFailed(nonce, PendingIssue.IssueStatus.ACCEPTED);
                }
                error = context.getString(R.string.history_import_not_found);
            } else {
                try {
                    count = importReceivedShare(nonce);
                } catch (Exception e) {
                    error = e.getMessage();
                }
            }
            if (callback != null) {
                final int c = count;
                final String err = error;
                mainHandler.post(() -> callback.onResult(c, err));
            }
        });
    }

    /** Give up on shared history without importing it. */
    public void dismissHistoryImport(String nonce) {
        executor.execute(() -> {
            if (historyAskStore != null) historyAskStore.removeReceived(nonce);
            if (pendingIssueManager != null) {
                pendingIssueManager.resolveHistoryImportFailed(nonce, PendingIssue.IssueStatus.REJECTED);
            }
        });
    }

    /**
     * Fetch and import one received answer. Must run on {@link #executor}.
     * <p>
     * On success the answer is forgotten and any failed-import issue closed. On failure the
     * attempt is counted; once the automatic attempts are used up the user is shown a
     * failed-import issue with Retry and Dismiss, and later failures refresh its error.
     *
     * @return the number of messages imported
     * @throws Exception with a user-readable message when the attempt failed
     */
    private int importReceivedShare(String nonce) throws Exception {
        HistoryAskStore.ReceivedShare share = historyAskStore != null
                ? historyAskStore.getReceived(nonce) : null;
        if (share == null) return 0;

        String senderFid = share.getSenderFid();
        int count;
        try {
            count = fetchAndImportShare(share);
        } catch (Exception e) {
            String reason = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            share.setAttempts(share.getAttempts() + 1);
            share.setLastAttemptAt(System.currentTimeMillis());
            share.setLastError(reason);
            historyAskStore.recordReceived(share);
            TimberLogger.w(TAG, "History import from %s failed (attempt %d): %s",
                    senderFid, share.getAttempts(), reason);

            if (share.waitsForRetry() && pendingIssueManager != null) {
                PendingIssue.HistoryImportFailedData data = new PendingIssue.HistoryImportFailedData();
                data.nonce = share.getId();
                data.senderFid = senderFid;
                data.imType = share.getImType();
                data.targetId = share.getTargetId();
                data.since = share.getSince() != null ? share.getSince() : 0L;
                data.before = share.getBefore() != null ? share.getBefore() : Long.MAX_VALUE;
                data.attempts = share.getAttempts();
                data.lastError = reason;
                PendingIssue raised = pendingIssueManager.addOrUpdateHistoryImportFailedIssue(data,
                        historyThreadName(share.getImType(), share.getTargetId()));
                if (raised != null) {
                    mainHandler.post(() -> {
                        for (ImListener l : listeners) l.onHistoryImportFailed(raised);
                    });
                }
            }
            throw new Exception(context.getString(R.string.history_import_failed, reason), e);
        }

        historyAskStore.removeReceived(nonce);
        if (pendingIssueManager != null) {
            pendingIssueManager.resolveHistoryImportFailed(nonce, PendingIssue.IssueStatus.ACCEPTED);
        }

        String sysText = context.getString(R.string.history_imported, count, senderFid);
        addSystemMessage(share.getImType(), share.getTargetId(), sysText);

        mainHandler.post(() -> {
            for (ImListener l : listeners) l.onHistoryImported(senderFid, count);
        });

        TimberLogger.i(TAG, "Imported %d messages from history shared by %s", count, senderFid);
        return count;
    }

    /**
     * Download, decrypt and import the file an answer points at.
     *
     * @throws Exception with a short reason when any step fails
     */
    private int fetchAndImportShare(HistoryAskStore.ReceivedShare share) throws Exception {
        if (share.getImType() == null || share.getTargetId() == null) {
            throw new Exception("request record incomplete");
        }
        Hat rawHat = JsonUtils.fromJson(share.getHatJson(), Hat.class);
        if (rawHat == null || rawHat.getId() == null) {
            throw new Exception(context.getString(R.string.history_import_not_a_hat));
        }
        String plainKey = rawHat.getKey();
        if (plainKey == null || plainKey.isEmpty()) {
            throw new Exception(context.getString(R.string.history_import_no_key));
        }

        // A HAT off the wire may carry the sender's local:// paths; they name files
        // on their device, not ours.
        DataSyncManager.stripLocalLocas(rawHat);

        HatManager hatManager = HatManager.getInstance(context, liveFid);
        hatManager.addHat(rawHat);
        hatManager.commit();

        DataSyncManager dsm = new DataSyncManager(context, hatManager);
        Setting setting = SettingManager.getInstance().getCurrentSetting();
        byte[] prikey = setting != null ? setting.decryptPrikey() : null;

        File outputFile = File.createTempFile("hist_", ".jsonl", context.getCacheDir());
        try {
            if (!dsm.downloadData(rawHat, prikey, outputFile)) {
                String err = dsm.getLastError();
                throw new Exception(err != null && !err.isEmpty() ? err : "download failed");
            }
            String jsonlContent = new String(Files.readAllBytes(outputFile.toPath()));
            return importHistory(jsonlContent, share.getImType(), share.getTargetId(),
                    share.getSince() != null ? share.getSince() : 0L,
                    share.getBefore() != null ? share.getBefore() : Long.MAX_VALUE);
        } finally {
            outputFile.delete();
        }
    }

    /**
     * Send a history request to a specific member.
     */
    public void requestHistory(ImType imType, String targetId, String targetFid,
                                Long sinceTs, Long beforeTs) {
        executor.execute(() -> {
            if (!hasReachableChannels(targetFid)) {
                String msg = context.getString(R.string.owner_no_reachable_channels);
                mainHandler.post(() -> {
                    for (ImListener l : listeners) l.onError(msg);
                });
                return;
            }

            long now = System.currentTimeMillis();
            long since = sinceTs != null ? sinceTs : 0L;
            long before = beforeTs != null ? beforeTs : now;

            Map<String, Object> reqMap = new HashMap<>();
            reqMap.put("imType", imType.name());
            reqMap.put("targetId", targetId);
            reqMap.put("since", since);
            reqMap.put("before", before);

            String content = JsonUtils.toJson(reqMap);
            String nonce = generateSymkeyNonce();

            ImMessage request = ImMessage.createRequest(
                    ImType.P2P, liveFid, targetFid,
                    RequestType.HISTORY, content
            );
            request.setRequestId(nonce);

            // Remembered before it leaves, and on disk: the answer needs a person to approve
            // it, so it usually arrives after a restart, and must match who and what was asked.
            HistoryAskStore.HistoryAsk ask = new HistoryAskStore.HistoryAsk();
            ask.setId(nonce);
            ask.setAskedFid(targetFid);
            ask.setImType(imType);
            ask.setTargetId(targetId);
            ask.setSince(since);
            ask.setBefore(before);
            ask.setSentAt(now);
            historyAskStore.record(ask);

            MessageQueue.SendResult result = p2pHandler.send(request);
            if (result == MessageQueue.SendResult.SUCCESS) {
                String sysText = context.getString(R.string.history_request_sent, targetFid);
                addSystemMessage(imType, targetId, sysText);
                TimberLogger.i(TAG, "Sent history request for %s %s to %s (nonce=%s)",
                        imType.name(), targetId, targetFid, nonce);
            } else {
                historyAskStore.remove(nonce);
                TimberLogger.w(TAG, "Failed to send history request to %s: %s", targetFid, result);
            }
        });
    }

    /** Outcome of sharing history; runs on the main thread. {@code error} is null on success. */
    public interface HistoryShareCallback {
        void onResult(int sharedCount, String error);
    }

    /**
     * The history request data behind an undecided HISTORY_REQUEST issue, or null when the issue
     * is not one or has already been decided.
     */
    private PendingIssue.HistoryRequestData openHistoryRequest(String issueId) {
        if (pendingIssueManager == null || issueId == null) return null;
        PendingIssue issue = pendingIssueManager.getIssue(issueId);
        if (issue == null || issue.getIssueType() != PendingIssue.IssueType.HISTORY_REQUEST) return null;
        if (issue.getStatus() != PendingIssue.IssueStatus.PENDING
                && issue.getStatus() != PendingIssue.IssueStatus.DEFERRED) return null;
        PendingIssue.HistoryRequestData data = issue.getDataAs(PendingIssue.HistoryRequestData.class);
        if (data == null || data.imType == null || data.targetId == null || data.requesterFid == null) {
            return null;
        }
        return data;
    }

    /**
     * How many messages approving a history request would hand over — shown before the user
     * agrees, because "share your history" means something very different at 3 messages and at
     * 3000. Reads the message store, so call it off the main thread. -1 when the issue is not an
     * undecided history request.
     */
    public int countHistoryRequestMessages(String issueId) {
        PendingIssue.HistoryRequestData data = openHistoryRequest(issueId);
        if (data == null || messagesDb == null) return -1;
        return getMessages(data.imType, data.targetId, 0, data.since, data.before).size();
    }

    /**
     * Decline a history request. Nothing is sent: a refusal on the wire would only tell the
     * requester to try somebody else sooner.
     */
    public void declineHistoryRequest(String issueId) {
        if (pendingIssueManager == null || issueId == null) return;
        pendingIssueManager.resolveHistoryRequest(issueId, PendingIssue.IssueStatus.REJECTED);
    }

    /**
     * Approve a history request: export messages, upload to DISK, and send response.
     * <p>
     * The request stays open when nothing is sent — an empty range, a failed upload — so the user
     * can retry or decline it; it is marked accepted only once the answer is on its way.
     */
    public void approveHistoryRequest(String issueId, HistoryShareCallback callback) {
        executor.execute(() -> {
            String error = null;
            int shared = 0;
            try {
                PendingIssue.HistoryRequestData data = openHistoryRequest(issueId);
                if (data == null) {
                    error = context.getString(R.string.history_request_not_open);
                } else {
                    shared = shareHistory(data);
                    pendingIssueManager.resolveHistoryRequest(issueId, PendingIssue.IssueStatus.ACCEPTED);
                }
            } catch (HistoryShareException e) {
                error = e.getMessage();
            } catch (Exception e) {
                TimberLogger.e(TAG, e, "Failed to approve history request: %s", e.getMessage());
                error = context.getString(R.string.history_share_failed, String.valueOf(e.getMessage()));
            }
            if (callback != null) {
                final int count = shared;
                final String err = error;
                mainHandler.post(() -> callback.onResult(count, err));
            }
        });
    }

    /** A history share that did not go, with a message fit for the user. */
    private static final class HistoryShareException extends Exception {
        HistoryShareException(String message) { super(message); }
    }

    /** Export, upload and answer. Returns how many messages went. */
    private int shareHistory(PendingIssue.HistoryRequestData data) throws Exception {
        String requesterFid = data.requesterFid;

        // Checked again rather than trusted from when the request arrived: membership may have
        // changed while it waited for the user.
        HistoryRequestPayload req = new HistoryRequestPayload(data.imType,
                data.requestedTargetId != null ? data.requestedTargetId : data.targetId,
                data.since, data.before);
        String targetId = resolveHistoryThread(req, requesterFid);
        if (targetId == null || !targetId.equals(data.targetId)) {
            TimberLogger.w(TAG, "History approval refused: %s has no part in %s %s",
                    requesterFid, data.imType.name(), data.targetId);
            throw new HistoryShareException(
                    context.getString(R.string.history_request_not_member, requesterFid));
        }
        ImType imType = data.imType;
        Long sinceTs = data.since;
        Long beforeTs = data.before;

        // Nothing is sent for an empty range: it would cost a DISK upload to say nothing.
        if (getMessages(imType, targetId, 1, sinceTs, beforeTs).isEmpty()) {
            throw new HistoryShareException(context.getString(R.string.history_nothing_in_range));
        }

        File exportFile = exportConversationToFile(imType, targetId, sinceTs, beforeTs,
                requesterFid, req.targetId, context.getCacheDir());
        if (exportFile == null || !exportFile.exists() || exportFile.length() == 0) {
            TimberLogger.w(TAG, "Export file is empty or null");
            throw new HistoryShareException(context.getString(R.string.history_share_failed, "export"));
        }

        try {
            HatManager hatManager = HatManager.getInstance(context, liveFid);

            byte[] hashBytes = Hash.sha256x2Bytes(exportFile);
            String did = Hex.toHex(hashBytes);

            Hat rawHat = new Hat();
            rawHat.setId(did);
            rawHat.setName(buildExportFilename(imType, targetId, sinceTs, beforeTs));
            rawHat.setSize(exportFile.length());
            rawHat.setBorn(System.currentTimeMillis());
            rawHat.setLast(System.currentTimeMillis());

            hatManager.addHat(rawHat);
            hatManager.commit();

            DataSyncManager dsm = new DataSyncManager(context, hatManager);
            com.fc.fc_ajdk.data.fcData.DiskItem diskItem = dsm.uploadData(exportFile, rawHat, false);

            if (diskItem == null) {
                TimberLogger.w(TAG, "Failed to upload history to DISK: %s", dsm.getLastError());
                throw new HistoryShareException(context.getString(R.string.history_share_failed,
                        String.valueOf(dsm.getLastError())));
            }

            // Send a detached copy: local:// locations are this device's absolute paths,
            // useless to the requester, and the plaintext symkey below must not be
            // written back into the local HAT database.
            Hat wireHat = DataSyncManager.toWireHat(rawHat);
            if (wireHat == null) {
                TimberLogger.w(TAG, "Failed to prepare history HAT for sending");
                throw new HistoryShareException(context.getString(R.string.history_share_failed, "HAT"));
            }
            byte[] symkey = dsm.getLastSymkey();
            wireHat.setKey(Hex.toHex(symkey));

            ImMessage response = new ImMessage();
            response.setType(ImType.P2P);
            response.setSenderId(liveFid);
            response.setTargetId(requesterFid);
            response.setContentType(ContentType.HISTORY);
            response.setContent(wireHat.toJson());
            response.setRequestId(data.nonce);
            response.setTimestamp(System.currentTimeMillis());

            send(response);

            int msgCount = countExportedMessages(exportFile);
            String sysText = context.getString(R.string.history_shared, msgCount, requesterFid);
            addSystemMessage(imType, targetId, sysText);

            TimberLogger.i(TAG, "Approved history request: shared %d messages to %s",
                    msgCount, requesterFid);
            return msgCount;
        } finally {
            exportFile.delete();
        }
    }

    private int countExportedMessages(File file) {
        try {
            List<String> lines = Files.readAllLines(file.toPath());
            return Math.max(0, lines.size() - 1);
        } catch (Exception e) {
            return 0;
        }
    }

    // ========== Conversation Export / Import ==========

    /**
     * Export conversation messages to a JSONL file. Each line is one ImMessage JSON.
     * For team/room messages, plain text content is exported and cipher is cleared.
     *
     * @param targetId          the thread on this device
     * @param requestedTargetId the thread as the requester named it, echoed in the meta line
     *                          (for P2P that is our FID, while {@code targetId} is theirs)
     */
    public File exportConversationToFile(ImType type, String targetId, Long sinceTs, Long beforeTs,
                                          String sharedToFid, String requestedTargetId,
                                          File outputDir) {
        List<ImMessage> messages = getMessages(type, targetId, 0, sinceTs, beforeTs);
        Collections.sort(messages, (a, b) -> {
            Long aTime = a.getTimestamp() != null ? a.getTimestamp() : 0L;
            Long bTime = b.getTimestamp() != null ? b.getTimestamp() : 0L;
            return aTime.compareTo(bTime);
        });

        String filename = buildExportFilename(type, targetId, sinceTs, beforeTs);
        File outputFile = new File(outputDir, filename);

        try (BufferedWriter writer = new BufferedWriter(new FileWriter(outputFile))) {
            ExportMeta meta = ExportMeta.createHistory(liveFid, type.name(),
                    requestedTargetId != null ? requestedTargetId : targetId,
                    sinceTs, beforeTs, sharedToFid);
            writer.write(meta.toJson());
            writer.newLine();

            for (ImMessage msg : messages) {
                if (msg.getContent() != null) {
                    msg.setBody(null);
                }
                writer.write(msg.toJson());
                writer.newLine();
            }
            return outputFile;
        } catch (IOException e) {
            TimberLogger.e(TAG, "Failed to export conversation to file: %s", e.getMessage());
            return null;
        }
    }

    public String buildExportFilename(ImType type, String targetId, Long sinceTs, Long beforeTs) {
        StringBuilder sb = new StringBuilder();
        sb.append(type.name().toLowerCase());
        sb.append('_');
        
        if (type == ImType.P2P) {
            String a = liveFid;
            String b = targetId;
            if (a.compareTo(b) > 0) { String tmp = a; a = b; b = tmp; }
            sb.append(a).append('_').append(b);
        } else {
            sb.append(targetId);
        }
        
        sb.append('_');
        sb.append(sinceTs != null ? sinceTs : 0);
        sb.append('_');
        sb.append(beforeTs != null ? beforeTs : System.currentTimeMillis());
        sb.append(".imhist");
        
        return sb.toString();
    }
    
    /**
     * Import an answered history request's messages from a JSONL string, into the thread that
     * was asked about and nowhere else.
     * <p>
     * First line may be an ExportMeta (skipped). Each subsequent line is an ImMessage JSON.
     * The file was written by the other side, so each line is checked against our own record of
     * the request: a line belonging to any other conversation, or timed outside the requested
     * range, is skipped. Duplicate messages (by ID) are skipped. Imported messages are marked as
     * IMPORTED.
     */
    private int importHistory(String historyJsonl, ImType imType, String threadId,
                              long since, long before) {
        if (historyJsonl == null || historyJsonl.isEmpty()) return 0;

        try {
            String[] lines = historyJsonl.split("\n");
            int imported = 0;
            ImMessage newest = null;

            for (String line : lines) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) continue;

                ExportMeta meta = null;
                try {
                    meta = ExportMeta.fromJson(trimmed);
                } catch (Exception ignored) {}
                if (meta != null && meta.getVersion() != null && meta.getEntityType() != null) {
                    continue;
                }

                ImMessage msg = ImMessage.fromJson(trimmed);
                if (msg == null || msg.getId() == null) continue;
                if (msg.getContentType() == ContentType.RECEIPT) continue;
                if (!isInThread(msg, imType, threadId)) continue;
                Long ts = msg.getTimestamp();
                if (ts == null || ts < since || ts >= before) continue;
                if (messagesDb.get(msg.getId()) != null) continue;

                msg.setStatus(MessageStatus.IMPORTED);
                msg.setUnread(false);
                // The sharer's copy is already folded; an amendment that reached us
                // before the history did still applies on top of it.
                applyPendingAmends(msg, false);
                messagesDb.put(msg.getId(), msg);
                addToConversationIndex(msg);
                if (newest == null || ts > newest.getTimestamp()) newest = msg;
                imported++;
            }
            if (newest != null) recordBackfill(newest);
            return imported;
        } catch (Exception e) {
            TimberLogger.e(TAG, "Failed to import conversation: %s", e.getMessage());
            return 0;
        }
    }

    /**
     * Update a thread's conversation for messages filed after the fact. Unlike
     * {@link #updateConversation}, the unread count is left as it was — a backfill is not news —
     * and the preview only moves forward, so an old imported message cannot replace a newer
     * last message.
     */
    private void recordBackfill(ImMessage newest) {
        String convId = newest.getType().name() + "_" +
                (newest.getType() == ImType.P2P
                        ? newest.getConversationPartnerId(liveFid)
                        : newest.getTargetId());
        Conversation conv = conversationsDb.get(convId);
        if (conv == null) {
            conv = Conversation.fromMessage(newest, liveFid);
            conv.setUnreadCount(0);
        } else {
            Long last = conv.getLastMessageTime();
            if (last != null && newest.getTimestamp() <= last) return;
            conv.updateWithMessage(newest);
        }

        if (conv.getDisplayName() == null && newest.getType() == ImType.P2P) {
            TalkPartner partner = talkPartnersDb.get(newest.getConversationPartnerId(liveFid));
            if (partner != null && partner.getCid() != null) {
                conv.setDisplayName(partner.getCid());
            }
        }

        conversationsDb.put(conv.getId(), conv);
        final Conversation finalConv = conv;
        mainHandler.post(() -> {
            for (ImListener l : listeners) l.onConversationUpdated(finalConv);
        });
    }

    /**
     * Whether a message belongs to the given thread on this device. For P2P both ends must be
     * us and the partner: a line from the partner to somebody else is not part of our chat.
     */
    private boolean isInThread(ImMessage msg, ImType type, String threadId) {
        if (type == null || threadId == null || msg.getType() != type) return false;
        if (type != ImType.P2P) return threadId.equals(msg.getTargetId());
        String sender = msg.getSenderId();
        String target = msg.getTargetId();
        return (liveFid.equals(sender) && threadId.equals(target))
                || (threadId.equals(sender) && liveFid.equals(target));
    }
}
