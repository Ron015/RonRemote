package com.ronremote.file_transfer;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import androidx.documentfile.provider.DocumentFile;

import com.ronremote.RonRemoteApplication;
import com.ronremote.device_management.TransferHistoryDao;
import com.ronremote.device_management.TransferHistoryEntity;
import com.ronremote.ipv6_network.Ipv6DirectTransport;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Storage Access Framework (SAF) file browser and encrypted chunked multi-file transfer manager.
 * Supports:
 * - Browsing user-approved SAF directory trees (API 23-35 scoped-storage compliant)
 * - Multiple concurrent/queued uploads & downloads
 * - Real-time progress %, speed (bytes/sec), byte-offset pause/resume, and cancellation
 * - Persistent Room transfer history logging
 */
public class FileTransferManager {

    private static final int CHUNK_SIZE = 48 * 1024; // 48 KB chunks
    private static final byte CMD_LIST_REQ = 0x10;
    private static final byte CMD_LIST_RESP = 0x11;
    private static final byte CMD_FILE_META = 0x20;
    private static final byte CMD_FILE_CHUNK = 0x21;
    private static final byte CMD_FILE_CONTROL = 0x22; // PAUSE, RESUME, CANCEL

    public static class RemoteFileEntry {
        public final String name;
        public final String uriString;
        public final boolean directory;
        public final long sizeBytes;
        public final long lastModified;

        public RemoteFileEntry(String name, String uriString, boolean directory, long sizeBytes, long lastModified) {
            this.name = name;
            this.uriString = uriString;
            this.directory = directory;
            this.sizeBytes = sizeBytes;
            this.lastModified = lastModified;
        }
    }

    public static class ActiveTransfer {
        public final String transferId;
        public final String fileName;
        public final String direction; // UPLOAD or DOWNLOAD
        public final Uri sourceUri;
        public long totalBytes;
        public volatile long transferredBytes;
        public volatile long speedBytesPerSec;
        public volatile String state; // RUNNING, PAUSED, CANCELLED, COMPLETED, FAILED

        public ActiveTransfer(String transferId, String fileName, String direction, Uri sourceUri, long totalBytes) {
            this.transferId = transferId;
            this.fileName = fileName;
            this.direction = direction;
            this.sourceUri = sourceUri;
            this.totalBytes = totalBytes;
            this.state = "RUNNING";
        }

        public int getProgressPercent() {
            if (totalBytes <= 0) return 0;
            return (int) Math.min(100, (transferredBytes * 100L) / totalBytes);
        }
    }

    public interface FileTransferListener {
        void onRemoteDirectoryListed(List<RemoteFileEntry> entries);
        void onTransferUpdated(ActiveTransfer transfer);
        void onError(String message);
    }

    private final Context appContext;
    private final TransferHistoryDao transferDao;
    private final ExecutorService transferPool = Executors.newFixedThreadPool(3);
    private final Map<String, ActiveTransfer> activeTransfers = new ConcurrentHashMap<>();
    private final Map<String, OutputStream> incomingStreams = new ConcurrentHashMap<>();

    private Uri approvedRootTreeUri;
    private Ipv6DirectTransport transport;
    private FileTransferListener listener;

    public FileTransferManager(Context context) {
        this.appContext = context.getApplicationContext();
        this.transferDao = RonRemoteApplication.getInstance().getDatabase().transferHistoryDao();
    }

    public void attachTransport(Ipv6DirectTransport transport) {
        this.transport = transport;
    }

    public void setListener(FileTransferListener listener) {
        this.listener = listener;
    }

    public void setApprovedRootFolder(Uri treeUri, boolean persistPermission) {
        this.approvedRootTreeUri = treeUri;
        if (persistPermission && treeUri != null) {
            try {
                appContext.getContentResolver().takePersistableUriPermission(
                        treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                );
            } catch (SecurityException ignored) {
            }
        }
    }

    public List<RemoteFileEntry> listLocalApprovedFolder() {
        List<RemoteFileEntry> entries = new ArrayList<>();
        if (approvedRootTreeUri == null) {
            return entries;
        }
        DocumentFile root = DocumentFile.fromTreeUri(appContext, approvedRootTreeUri);
        if (root == null || !root.exists()) {
            return entries;
        }
        for (DocumentFile child : root.listFiles()) {
            entries.add(new RemoteFileEntry(
                    child.getName() != null ? child.getName() : "unnamed",
                    child.getUri().toString(),
                    child.isDirectory(),
                    child.length(),
                    child.lastModified()
            ));
        }
        return entries;
    }

    public void requestRemoteDirectoryListing() {
        if (transport == null || !transport.isConnected()) return;
        transport.sendEncryptedFrame(Ipv6DirectTransport.CHANNEL_FILE, new byte[]{CMD_LIST_REQ});
    }

    public ActiveTransfer enqueueUpload(Uri fileUri) {
        DocumentFile doc = DocumentFile.fromSingleUri(appContext, fileUri);
        String name = (doc != null && doc.getName() != null) ? doc.getName() : "upload_" + System.currentTimeMillis();
        long size = doc != null ? doc.length() : 0L;
        String id = UUID.randomUUID().toString().substring(0, 12);

        ActiveTransfer transfer = new ActiveTransfer(id, name, "UPLOAD", fileUri, size);
        activeTransfers.put(id, transfer);
        notifyTransfer(transfer);
        startOrResumeUpload(transfer);
        return transfer;
    }

    public void pauseTransfer(String transferId) {
        ActiveTransfer t = activeTransfers.get(transferId);
        if (t != null && "RUNNING".equals(t.state)) {
            t.state = "PAUSED";
            sendControlCommand(transferId, "PAUSE");
            notifyTransfer(t);
            persistHistory(t);
        }
    }

    public void resumeTransfer(String transferId) {
        ActiveTransfer t = activeTransfers.get(transferId);
        if (t != null && "PAUSED".equals(t.state)) {
            t.state = "RUNNING";
            sendControlCommand(transferId, "RESUME");
            notifyTransfer(t);
            if ("UPLOAD".equals(t.direction)) {
                startOrResumeUpload(t);
            }
        }
    }

    public void cancelTransfer(String transferId) {
        ActiveTransfer t = activeTransfers.get(transferId);
        if (t != null) {
            t.state = "CANCELLED";
            sendControlCommand(transferId, "CANCEL");
            closeIncomingStream(transferId);
            notifyTransfer(t);
            persistHistory(t);
        }
    }

    private void startOrResumeUpload(ActiveTransfer transfer) {
        transferPool.execute(() -> {
            if (transport == null || !transport.isConnected()) {
                transfer.state = "FAILED";
                notifyTransfer(transfer);
                return;
            }
            try (InputStream is = appContext.getContentResolver().openInputStream(transfer.sourceUri)) {
                if (is == null) {
                    transfer.state = "FAILED";
                    notifyTransfer(transfer);
                    return;
                }
                if (transfer.transferredBytes == 0) {
                    JSONObject meta = new JSONObject();
                    meta.put("id", transfer.transferId);
                    meta.put("name", transfer.fileName);
                    meta.put("size", transfer.totalBytes);
                    sendTypedJson(CMD_FILE_META, meta);
                } else {
                    long skipped = is.skip(transfer.transferredBytes);
                    if (skipped < transfer.transferredBytes) {
                        transfer.transferredBytes = skipped;
                    }
                }

                byte[] buffer = new byte[CHUNK_SIZE];
                long windowStart = System.currentTimeMillis();
                long windowBytes = 0;

                int read;
                while ("RUNNING".equals(transfer.state) && (read = is.read(buffer)) != -1) {
                    sendFileChunk(transfer.transferId, transfer.transferredBytes, buffer, read);
                    transfer.transferredBytes += read;
                    windowBytes += read;

                    long now = System.currentTimeMillis();
                    if (now - windowStart >= 400) {
                        transfer.speedBytesPerSec = (windowBytes * 1000L) / Math.max(1, now - windowStart);
                        windowBytes = 0;
                        windowStart = now;
                        notifyTransfer(transfer);
                    }
                }

                if ("RUNNING".equals(transfer.state)) {
                    transfer.state = "COMPLETED";
                    transfer.speedBytesPerSec = 0;
                    notifyTransfer(transfer);
                    persistHistory(transfer);
                }
            } catch (Exception e) {
                transfer.state = "FAILED";
                notifyTransfer(transfer);
                persistHistory(transfer);
                if (listener != null) listener.onError("Upload failed: " + e.getMessage());
            }
        });
    }

    public void onFileFrameReceived(byte[] payload) {
        if (payload == null || payload.length < 1) return;
        byte cmd = payload[0];
        try {
            if (cmd == CMD_LIST_REQ) {
                List<RemoteFileEntry> local = listLocalApprovedFolder();
                JSONArray arr = new JSONArray();
                for (RemoteFileEntry e : local) {
                    JSONObject o = new JSONObject();
                    o.put("name", e.name);
                    o.put("uri", e.uriString);
                    o.put("dir", e.directory);
                    o.put("size", e.sizeBytes);
                    o.put("mod", e.lastModified);
                    arr.put(o);
                }
                JSONObject resp = new JSONObject();
                resp.put("files", arr);
                sendTypedJson(CMD_LIST_RESP, resp);
            } else if (cmd == CMD_LIST_RESP) {
                String json = new String(payload, 1, payload.length - 1, StandardCharsets.UTF_8);
                JSONArray arr = new JSONObject(json).getJSONArray("files");
                List<RemoteFileEntry> entries = new ArrayList<>();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    entries.add(new RemoteFileEntry(
                            o.getString("name"),
                            o.getString("uri"),
                            o.getBoolean("dir"),
                            o.getLong("size"),
                            o.getLong("mod")
                    ));
                }
                if (listener != null) listener.onRemoteDirectoryListed(entries);
            } else if (cmd == CMD_FILE_META) {
                String json = new String(payload, 1, payload.length - 1, StandardCharsets.UTF_8);
                JSONObject meta = new JSONObject(json);
                prepareIncomingFile(meta.getString("id"), meta.getString("name"), meta.getLong("size"));
            } else if (cmd == CMD_FILE_CHUNK) {
                handleIncomingChunk(payload);
            } else if (cmd == CMD_FILE_CONTROL) {
                String json = new String(payload, 1, payload.length - 1, StandardCharsets.UTF_8);
                JSONObject ctrl = new JSONObject(json);
                String id = ctrl.getString("id");
                String action = ctrl.getString("action");
                ActiveTransfer t = activeTransfers.get(id);
                if (t != null) {
                    if ("CANCEL".equals(action)) {
                        t.state = "CANCELLED";
                        closeIncomingStream(id);
                    } else if ("PAUSE".equals(action)) {
                        t.state = "PAUSED";
                    } else if ("RESUME".equals(action)) {
                        t.state = "RUNNING";
                    }
                    notifyTransfer(t);
                }
            }
        } catch (Exception e) {
            if (listener != null) listener.onError("File protocol error: " + e.getMessage());
        }
    }

    private void prepareIncomingFile(String id, String name, long size) throws Exception {
        if (approvedRootTreeUri == null) {
            if (listener != null) listener.onError("Select an approved SAF destination folder first.");
            return;
        }
        DocumentFile root = DocumentFile.fromTreeUri(appContext, approvedRootTreeUri);
        if (root == null) return;
        DocumentFile outDoc = root.createFile("application/octet-stream", name);
        if (outDoc == null) return;
        OutputStream os = appContext.getContentResolver().openOutputStream(outDoc.getUri());
        if (os == null) return;
        incomingStreams.put(id, os);
        ActiveTransfer transfer = new ActiveTransfer(id, name, "DOWNLOAD", outDoc.getUri(), size);
        activeTransfers.put(id, transfer);
        notifyTransfer(transfer);
    }

    private void handleIncomingChunk(byte[] payload) throws Exception {
        ByteBuffer buf = ByteBuffer.wrap(payload, 1, payload.length - 1);
        int idLen = buf.getShort() & 0xFFFF;
        byte[] idBytes = new byte[idLen];
        buf.get(idBytes);
        String id = new String(idBytes, StandardCharsets.UTF_8);
        long offset = buf.getLong();
        byte[] chunk = new byte[buf.remaining()];
        buf.get(chunk);

        ActiveTransfer transfer = activeTransfers.get(id);
        OutputStream os = incomingStreams.get(id);
        if (transfer == null || os == null || !"RUNNING".equals(transfer.state)) return;

        os.write(chunk);
        transfer.transferredBytes = offset + chunk.length;
        if (transfer.transferredBytes >= transfer.totalBytes && transfer.totalBytes > 0) {
            os.flush();
            closeIncomingStream(id);
            transfer.state = "COMPLETED";
            persistHistory(transfer);
        }
        notifyTransfer(transfer);
    }

    private void sendFileChunk(String id, long offset, byte[] data, int length) {
        byte[] idBytes = id.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(1 + 2 + idBytes.length + 8 + length);
        buf.put(CMD_FILE_CHUNK);
        buf.putShort((short) idBytes.length);
        buf.put(idBytes);
        buf.putLong(offset);
        buf.put(data, 0, length);
        transport.sendEncryptedFrame(Ipv6DirectTransport.CHANNEL_FILE, buf.array());
    }

    private void sendControlCommand(String transferId, String action) {
        if (transport == null || !transport.isConnected()) return;
        try {
            JSONObject obj = new JSONObject();
            obj.put("id", transferId);
            obj.put("action", action);
            sendTypedJson(CMD_FILE_CONTROL, obj);
        } catch (Exception ignored) {}
    }

    private void sendTypedJson(byte cmd, JSONObject obj) {
        byte[] jsonBytes = obj.toString().getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[1 + jsonBytes.length];
        out[0] = cmd;
        System.arraycopy(jsonBytes, 0, out, 1, jsonBytes.length);
        transport.sendEncryptedFrame(Ipv6DirectTransport.CHANNEL_FILE, out);
    }

    private void closeIncomingStream(String id) {
        OutputStream os = incomingStreams.remove(id);
        if (os != null) {
            try { os.close(); } catch (Exception ignored) {}
        }
    }

    private void notifyTransfer(ActiveTransfer t) {
        if (listener != null) listener.onTransferUpdated(t);
    }

    private void persistHistory(ActiveTransfer t) {
        RonRemoteApplication.getInstance().getIoExecutor().execute(() -> {
            TransferHistoryEntity e = new TransferHistoryEntity();
            e.transferId = t.transferId;
            e.fileName = t.fileName;
            e.direction = t.direction;
            e.totalBytes = t.totalBytes;
            e.transferredBytes = t.transferredBytes;
            e.status = t.state;
            e.timestamp = System.currentTimeMillis();
            transferDao.upsert(e);
        });
    }

    public List<ActiveTransfer> getActiveTransfers() {
        return new ArrayList<>(activeTransfers.values());
    }
}
