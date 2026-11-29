package com.ronremote.file_transfer;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Environment;

import androidx.documentfile.provider.DocumentFile;

import com.ronremote.RonRemoteApplication;
import com.ronremote.device_management.TransferHistoryDao;
import com.ronremote.device_management.TransferHistoryEntity;
import com.ronremote.ipv6_network.Ipv6DirectTransport;
import com.ronremote.security.CompatUtils;
import com.ronremote.session_management.ChannelSender;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Full-storage Android File Manager & encrypted chunked multi-file transfer engine.
 * Works seamlessly over Firebase-signaled WebRTC DataChannel via ChannelSender.
 * Supports:
 * - Full external storage browsing (/storage/emulated/0) on both Local & Remote devices
 * - Remote directory listing, Download from Remote, Upload to Remote, Mkdir, Rename, Delete
 * - Real-time progress %, speed (bytes/sec), pause/resume, cancellation, and backpressure pacing
 * - Persistent Room transfer history logging
 */
public class FileTransferManager {

    private static final int CHUNK_SIZE = 12 * 1024; // 12 KB chunks fit cleanly inside single WebRTC SCTP frames
    private static final byte CMD_LIST_REQ = 0x10;
    private static final byte CMD_LIST_RESP = 0x11;
    private static final byte CMD_DOWNLOAD_REQ = 0x12;
    private static final byte CMD_MKDIR_REQ = 0x13;
    private static final byte CMD_DELETE_REQ = 0x14;
    private static final byte CMD_RENAME_REQ = 0x15;
    private static final byte CMD_OP_RESULT = 0x16;

    private static final byte CMD_FILE_META = 0x20;
    private static final byte CMD_FILE_CHUNK = 0x21;
    private static final byte CMD_FILE_CONTROL = 0x22;
    private static final byte CMD_FILE_DONE = 0x23;

    public static class RemoteFileEntry {
        public final String name;
        public final String fullPath;
        public final boolean directory;
        public final long sizeBytes;
        public final long lastModified;
        public final int childCount;

        public RemoteFileEntry(String name, String fullPath, boolean directory, long sizeBytes, long lastModified, int childCount) {
            this.name = name;
            this.fullPath = fullPath;
            this.directory = directory;
            this.sizeBytes = sizeBytes;
            this.lastModified = lastModified;
            this.childCount = childCount;
        }
    }

    public static class ActiveTransfer {
        public final String transferId;
        public final String fileName;
        public final String direction; // UPLOAD or DOWNLOAD
        public final String sourcePath; // File path or Uri string
        public final Uri sourceUri;
        public final String destDir;
        public long totalBytes;
        public volatile long transferredBytes;
        public volatile long speedBytesPerSec;
        public volatile String state; // RUNNING, PAUSED, CANCELLED, COMPLETED, FAILED
        public volatile long lastSpeedWindowMs;
        public volatile long windowBytes;

        public ActiveTransfer(String transferId, String fileName, String direction, String sourcePath, Uri sourceUri, String destDir, long totalBytes) {
            this.transferId = transferId;
            this.fileName = fileName;
            this.direction = direction;
            this.sourcePath = sourcePath;
            this.sourceUri = sourceUri;
            this.destDir = destDir;
            this.totalBytes = totalBytes;
            this.state = "RUNNING";
            this.lastSpeedWindowMs = System.currentTimeMillis();
        }

        public int getProgressPercent() {
            if (totalBytes <= 0) return "COMPLETED".equals(state) ? 100 : 0;
            return (int) Math.min(100, (transferredBytes * 100L) / totalBytes);
        }
    }

    public interface FileTransferListener {
        void onRemoteDirectoryListed(String currentPath, String parentPath, boolean remoteHasPermission, List<RemoteFileEntry> entries);
        void onTransferUpdated(ActiveTransfer transfer);
        void onRemoteOperationMessage(String message, boolean refreshNeeded);
        void onError(String message);
    }

    private final Context appContext;
    private final TransferHistoryDao transferDao;
    private final ExecutorService transferPool = Executors.newFixedThreadPool(3);
    private final Map<String, ActiveTransfer> activeTransfers = new ConcurrentHashMap<>();
    private final Map<String, OutputStream> incomingStreams = new ConcurrentHashMap<>();
    private final Map<String, File> incomingFiles = new ConcurrentHashMap<>();

    private Uri approvedRootTreeUri;
    private ChannelSender channelSender;
    private FileTransferListener listener;

    public FileTransferManager(Context context) {
        this.appContext = context.getApplicationContext();
        this.transferDao = RonRemoteApplication.getInstance().getDatabase().transferHistoryDao();
    }

    public void attachChannelSender(ChannelSender sender) {
        this.channelSender = sender;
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

    public File getDefaultStorageRoot() {
        File ext = Environment.getExternalStorageDirectory();
        if (ext != null && ext.exists()) {
            return ext;
        }
        File fallback = appContext.getExternalFilesDir(null);
        return fallback != null ? fallback : appContext.getFilesDir();
    }

    public File getDefaultDownloadDir() {
        File downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        File target = new File(downloads, "RonRemote");
        if (!target.exists()) {
            //noinspection ResultOfMethodCallIgnored
            target.mkdirs();
        }
        if (target.exists() && target.canWrite()) {
            return target;
        }
        File fallback = new File(appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "RonRemote");
        if (!fallback.exists()) {
            //noinspection ResultOfMethodCallIgnored
            fallback.mkdirs();
        }
        return fallback;
    }

    public List<RemoteFileEntry> listLocalDirectory(String path) {
        File dir = (path == null || path.trim().isEmpty()) ? getDefaultStorageRoot() : new File(path);
        List<RemoteFileEntry> entries = new ArrayList<>();
        if (!dir.exists() || !dir.isDirectory()) {
            return entries;
        }
        File[] children = dir.listFiles();
        if (children == null) {
            return entries;
        }
        for (File f : children) {
            if (f == null) continue;
            int childCount = 0;
            if (f.isDirectory()) {
                String[] sub = f.list();
                childCount = sub != null ? sub.length : 0;
            }
            entries.add(new RemoteFileEntry(
                    f.getName(),
                    f.getAbsolutePath(),
                    f.isDirectory(),
                    f.isDirectory() ? 0L : f.length(),
                    f.lastModified(),
                    childCount
            ));
        }
        Collections.sort(entries, (a, b) -> {
            if (a.directory != b.directory) {
                return a.directory ? -1 : 1;
            }
            return a.name.toLowerCase(Locale.US).compareTo(b.name.toLowerCase(Locale.US));
        });
        return entries;
    }

    public boolean createLocalFolder(String parentPath, String folderName) {
        if (folderName == null || folderName.trim().isEmpty()) return false;
        String safe = folderName.trim().replace("/", "_");
        File parent = (parentPath == null || parentPath.isEmpty()) ? getDefaultStorageRoot() : new File(parentPath);
        File target = new File(parent, safe);
        return target.mkdirs();
    }

    public boolean deleteLocalPath(String path) {
        if (path == null || path.isEmpty()) return false;
        return deleteRecursive(new File(path));
    }

    public boolean renameLocalPath(String path, String newName) {
        if (path == null || newName == null || newName.trim().isEmpty()) return false;
        File src = new File(path);
        if (!src.exists() || src.getParentFile() == null) return false;
        File dst = new File(src.getParentFile(), newName.trim().replace("/", "_"));
        return src.renameTo(dst);
    }

    private boolean deleteRecursive(File f) {
        if (f == null || !f.exists()) return false;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File k : kids) {
                    deleteRecursive(k);
                }
            }
        }
        return f.delete();
    }

    public void requestRemoteDirectoryListing(String remotePath) {
        if (!isChannelReady()) {
            if (listener != null) listener.onError("Not connected to a remote device.");
            return;
        }
        try {
            JSONObject req = new JSONObject();
            req.put("path", remotePath == null ? "" : remotePath);
            sendTypedJson(CMD_LIST_REQ, req);
        } catch (Exception ignored) {
        }
    }

    public void requestRemoteDownload(String remoteFilePath) {
        if (!isChannelReady()) {
            if (listener != null) listener.onError("Not connected to a remote device.");
            return;
        }
        try {
            JSONObject req = new JSONObject();
            req.put("path", remoteFilePath);
            sendTypedJson(CMD_DOWNLOAD_REQ, req);
        } catch (Exception ignored) {
        }
    }

    public void requestRemoteMkdir(String parentPath, String folderName) {
        if (!isChannelReady()) return;
        try {
            JSONObject req = new JSONObject();
            req.put("parent", parentPath == null ? "" : parentPath);
            req.put("name", folderName);
            sendTypedJson(CMD_MKDIR_REQ, req);
        } catch (Exception ignored) {
        }
    }

    public void requestRemoteDelete(String remotePath) {
        if (!isChannelReady()) return;
        try {
            JSONObject req = new JSONObject();
            req.put("path", remotePath);
            sendTypedJson(CMD_DELETE_REQ, req);
        } catch (Exception ignored) {
        }
    }

    public void requestRemoteRename(String remotePath, String newName) {
        if (!isChannelReady()) return;
        try {
            JSONObject req = new JSONObject();
            req.put("path", remotePath);
            req.put("newName", newName);
            sendTypedJson(CMD_RENAME_REQ, req);
        } catch (Exception ignored) {
        }
    }

    public ActiveTransfer enqueueLocalFileUpload(File localFile, String remoteDestDir) {
        if (localFile == null || !localFile.exists() || !localFile.isFile()) {
            if (listener != null) listener.onError("Selected file cannot be read.");
            return null;
        }
        String id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        ActiveTransfer transfer = new ActiveTransfer(
                id,
                localFile.getName(),
                "UPLOAD",
                localFile.getAbsolutePath(),
                null,
                remoteDestDir == null ? "" : remoteDestDir,
                localFile.length()
        );
        activeTransfers.put(id, transfer);
        notifyTransfer(transfer);
        startOrResumeSend(transfer);
        return transfer;
    }

    public ActiveTransfer enqueueUpload(Uri fileUri, String remoteDestDir) {
        DocumentFile doc = DocumentFile.fromSingleUri(appContext, fileUri);
        String name = (doc != null && doc.getName() != null) ? doc.getName() : "upload_" + System.currentTimeMillis();
        long size = doc != null ? doc.length() : 0L;
        String id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);

        ActiveTransfer transfer = new ActiveTransfer(
                id,
                name,
                "UPLOAD",
                null,
                fileUri,
                remoteDestDir == null ? "" : remoteDestDir,
                size
        );
        activeTransfers.put(id, transfer);
        notifyTransfer(transfer);
        startOrResumeSend(transfer);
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
            if ("UPLOAD".equals(t.direction) && (t.sourcePath != null || t.sourceUri != null)) {
                startOrResumeSend(t);
            }
        }
    }

    public void cancelTransfer(String transferId) {
        ActiveTransfer t = activeTransfers.get(transferId);
        if (t != null) {
            t.state = "CANCELLED";
            sendControlCommand(transferId, "CANCEL");
            closeIncomingStream(transferId, true);
            notifyTransfer(t);
            persistHistory(t);
        }
    }

    private void startOrResumeSend(ActiveTransfer transfer) {
        transferPool.execute(() -> {
            if (!isChannelReady()) {
                transfer.state = "FAILED";
                notifyTransfer(transfer);
                if (listener != null) listener.onError("Transfer failed: not connected to peer.");
                return;
            }
            InputStream is = null;
            try {
                if (transfer.sourcePath != null) {
                    File f = new File(transfer.sourcePath);
                    if (transfer.totalBytes <= 0) transfer.totalBytes = f.length();
                    is = new FileInputStream(f);
                } else if (transfer.sourceUri != null) {
                    is = appContext.getContentResolver().openInputStream(transfer.sourceUri);
                }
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
                    meta.put("destDir", transfer.destDir == null ? "" : transfer.destDir);
                    sendTypedJson(CMD_FILE_META, meta);
                } else {
                    long remaining = transfer.transferredBytes;
                    while (remaining > 0) {
                        long skipped = is.skip(remaining);
                        if (skipped <= 0) break;
                        remaining -= skipped;
                    }
                }

                byte[] buffer = new byte[CHUNK_SIZE];
                long windowStart = System.currentTimeMillis();
                long windowBytes = 0;

                int read;
                while ("RUNNING".equals(transfer.state) && (read = is.read(buffer)) != -1) {
                    while (channelSender != null && channelSender.isBackpressured() && "RUNNING".equals(transfer.state)) {
                        Thread.sleep(15L);
                    }
                    if (!"RUNNING".equals(transfer.state)) break;
                    if (!isChannelReady()) {
                        throw new IllegalStateException("Connection lost during transfer");
                    }

                    sendFileChunk(transfer.transferId, transfer.transferredBytes, buffer, read);
                    transfer.transferredBytes += read;
                    windowBytes += read;

                    long now = System.currentTimeMillis();
                    if (now - windowStart >= 350) {
                        transfer.speedBytesPerSec = (windowBytes * 1000L) / Math.max(1, now - windowStart);
                        windowBytes = 0;
                        windowStart = now;
                        notifyTransfer(transfer);
                    }
                }

                if ("RUNNING".equals(transfer.state)) {
                    JSONObject done = new JSONObject();
                    done.put("id", transfer.transferId);
                    sendTypedJson(CMD_FILE_DONE, done);

                    transfer.state = "COMPLETED";
                    transfer.speedBytesPerSec = 0;
                    notifyTransfer(transfer);
                    persistHistory(transfer);
                }
            } catch (Exception e) {
                transfer.state = "FAILED";
                notifyTransfer(transfer);
                persistHistory(transfer);
                if (listener != null) listener.onError("Transfer failed: " + e.getMessage());
            } finally {
                if (is != null) {
                    try { is.close(); } catch (Exception ignored) {}
                }
            }
        });
    }

    public void onFileFrameReceived(byte[] payload) {
        if (payload == null || payload.length < 1) return;
        byte cmd = payload[0];
        try {
            if (cmd == CMD_LIST_REQ) {
                String json = payload.length > 1 ? new String(payload, 1, payload.length - 1, StandardCharsets.UTF_8) : "{}";
                String reqPath = new JSONObject(json).optString("path", "");
                File dir = reqPath.isEmpty() ? getDefaultStorageRoot() : new File(reqPath);
                if (!dir.exists() || !dir.isDirectory()) {
                    dir = getDefaultStorageRoot();
                }
                List<RemoteFileEntry> local = listLocalDirectory(dir.getAbsolutePath());
                JSONArray arr = new JSONArray();
                for (RemoteFileEntry e : local) {
                    JSONObject o = new JSONObject();
                    o.put("name", e.name);
                    o.put("path", e.fullPath);
                    o.put("dir", e.directory);
                    o.put("size", e.sizeBytes);
                    o.put("mod", e.lastModified);
                    o.put("cnt", e.childCount);
                    arr.put(o);
                }
                JSONObject resp = new JSONObject();
                resp.put("path", dir.getAbsolutePath());
                resp.put("parent", dir.getParent() != null ? dir.getParent() : "");
                resp.put("hasPerm", CompatUtils.hasFullStoragePermission(appContext));
                resp.put("files", arr);
                sendTypedJson(CMD_LIST_RESP, resp);

            } else if (cmd == CMD_LIST_RESP) {
                String json = new String(payload, 1, payload.length - 1, StandardCharsets.UTF_8);
                JSONObject root = new JSONObject(json);
                String currentPath = root.optString("path", "");
                String parentPath = root.optString("parent", "");
                boolean hasPerm = root.optBoolean("hasPerm", true);
                JSONArray arr = root.getJSONArray("files");
                List<RemoteFileEntry> entries = new ArrayList<>();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    entries.add(new RemoteFileEntry(
                            o.getString("name"),
                            o.getString("path"),
                            o.getBoolean("dir"),
                            o.getLong("size"),
                            o.getLong("mod"),
                            o.optInt("cnt", 0)
                    ));
                }
                if (listener != null) {
                    listener.onRemoteDirectoryListed(currentPath, parentPath, hasPerm, entries);
                }

            } else if (cmd == CMD_DOWNLOAD_REQ) {
                String json = new String(payload, 1, payload.length - 1, StandardCharsets.UTF_8);
                String requestedPath = new JSONObject(json).getString("path");
                File target = new File(requestedPath);
                if (!target.exists() || !target.isFile() || !target.canRead()) {
                    sendOpResult("Cannot read remote file: " + requestedPath, false);
                    return;
                }
                String id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
                ActiveTransfer outgoing = new ActiveTransfer(
                        id, target.getName(), "UPLOAD", target.getAbsolutePath(), null, "", target.length()
                );
                activeTransfers.put(id, outgoing);
                notifyTransfer(outgoing);
                startOrResumeSend(outgoing);

            } else if (cmd == CMD_MKDIR_REQ) {
                String json = new String(payload, 1, payload.length - 1, StandardCharsets.UTF_8);
                JSONObject o = new JSONObject(json);
                boolean ok = createLocalFolder(o.optString("parent", ""), o.optString("name", ""));
                sendOpResult(ok ? "Folder created on remote device." : "Failed to create folder (check All Files permission).", ok);

            } else if (cmd == CMD_DELETE_REQ) {
                String json = new String(payload, 1, payload.length - 1, StandardCharsets.UTF_8);
                String p = new JSONObject(json).getString("path");
                boolean ok = deleteLocalPath(p);
                sendOpResult(ok ? "Deleted on remote device." : "Failed to delete item.", ok);

            } else if (cmd == CMD_RENAME_REQ) {
                String json = new String(payload, 1, payload.length - 1, StandardCharsets.UTF_8);
                JSONObject o = new JSONObject(json);
                boolean ok = renameLocalPath(o.getString("path"), o.getString("newName"));
                sendOpResult(ok ? "Renamed on remote device." : "Failed to rename item.", ok);

            } else if (cmd == CMD_OP_RESULT) {
                String json = new String(payload, 1, payload.length - 1, StandardCharsets.UTF_8);
                JSONObject o = new JSONObject(json);
                if (listener != null) {
                    listener.onRemoteOperationMessage(o.optString("msg", ""), o.optBoolean("refresh", false));
                }

            } else if (cmd == CMD_FILE_META) {
                String json = new String(payload, 1, payload.length - 1, StandardCharsets.UTF_8);
                JSONObject meta = new JSONObject(json);
                prepareIncomingFile(
                        meta.getString("id"),
                        meta.getString("name"),
                        meta.getLong("size"),
                        meta.optString("destDir", "")
                );

            } else if (cmd == CMD_FILE_CHUNK) {
                handleIncomingChunk(payload);

            } else if (cmd == CMD_FILE_DONE) {
                String json = new String(payload, 1, payload.length - 1, StandardCharsets.UTF_8);
                String id = new JSONObject(json).getString("id");
                completeIncomingFile(id);

            } else if (cmd == CMD_FILE_CONTROL) {
                String json = new String(payload, 1, payload.length - 1, StandardCharsets.UTF_8);
                JSONObject ctrl = new JSONObject(json);
                String id = ctrl.getString("id");
                String action = ctrl.getString("action");
                ActiveTransfer t = activeTransfers.get(id);
                if (t != null) {
                    if ("CANCEL".equals(action)) {
                        t.state = "CANCELLED";
                        closeIncomingStream(id, true);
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

    private void prepareIncomingFile(String id, String rawName, long size, String destDirPath) throws Exception {
        String safeName = new File(rawName).getName();
        if (safeName.isEmpty()) safeName = "file_" + System.currentTimeMillis();

        File targetDir = null;
        if (destDirPath != null && !destDirPath.trim().isEmpty()) {
            File candidate = new File(destDirPath);
            if (candidate.exists() && candidate.isDirectory() && candidate.canWrite()) {
                targetDir = candidate;
            }
        }
        if (targetDir == null) {
            targetDir = getDefaultDownloadDir();
        }

        File outFile = resolveUniqueFile(targetDir, safeName);
        OutputStream os = new BufferedOutputStream(new FileOutputStream(outFile), 32 * 1024);
        incomingStreams.put(id, os);
        incomingFiles.put(id, outFile);

        ActiveTransfer transfer = new ActiveTransfer(
                id, outFile.getName(), "DOWNLOAD", outFile.getAbsolutePath(), null, targetDir.getAbsolutePath(), size
        );
        activeTransfers.put(id, transfer);
        notifyTransfer(transfer);
    }

    private File resolveUniqueFile(File dir, String name) {
        File candidate = new File(dir, name);
        if (!candidate.exists()) return candidate;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i < 1000; i++) {
            File alt = new File(dir, base + " (" + i + ")" + ext);
            if (!alt.exists()) return alt;
        }
        return new File(dir, System.currentTimeMillis() + "_" + name);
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
        transfer.windowBytes += chunk.length;

        long now = System.currentTimeMillis();
        if (now - transfer.lastSpeedWindowMs >= 350) {
            transfer.speedBytesPerSec = (transfer.windowBytes * 1000L) / Math.max(1, now - transfer.lastSpeedWindowMs);
            transfer.windowBytes = 0;
            transfer.lastSpeedWindowMs = now;
            notifyTransfer(transfer);
        }

        if (transfer.totalBytes > 0 && transfer.transferredBytes >= transfer.totalBytes) {
            completeIncomingFile(id);
        }
    }

    private void completeIncomingFile(String id) {
        ActiveTransfer transfer = activeTransfers.get(id);
        OutputStream os = incomingStreams.remove(id);
        File saved = incomingFiles.remove(id);
        if (os != null) {
            try {
                os.flush();
                os.close();
            } catch (Exception ignored) {
            }
        }
        if (transfer != null && !"COMPLETED".equals(transfer.state)) {
            transfer.state = "COMPLETED";
            transfer.speedBytesPerSec = 0;
            if (transfer.totalBytes <= 0) {
                transfer.totalBytes = transfer.transferredBytes;
            }
            notifyTransfer(transfer);
            persistHistory(transfer);
            if (listener != null && saved != null) {
                listener.onRemoteOperationMessage("Saved: " + saved.getAbsolutePath(), true);
            }
        }
    }

    private void sendOpResult(String message, boolean refresh) {
        if (!isChannelReady()) return;
        try {
            JSONObject obj = new JSONObject();
            obj.put("msg", message);
            obj.put("refresh", refresh);
            sendTypedJson(CMD_OP_RESULT, obj);
        } catch (Exception ignored) {
        }
    }

    private void sendFileChunk(String id, long offset, byte[] data, int length) {
        byte[] idBytes = id.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(1 + 2 + idBytes.length + 8 + length);
        buf.put(CMD_FILE_CHUNK);
        buf.putShort((short) idBytes.length);
        buf.put(idBytes);
        buf.putLong(offset);
        buf.put(data, 0, length);
        channelSender.sendFrame(Ipv6DirectTransport.CHANNEL_FILE, buf.array());
    }

    private void sendControlCommand(String transferId, String action) {
        if (!isChannelReady()) return;
        try {
            JSONObject obj = new JSONObject();
            obj.put("id", transferId);
            obj.put("action", action);
            sendTypedJson(CMD_FILE_CONTROL, obj);
        } catch (Exception ignored) {}
    }

    private void sendTypedJson(byte cmd, JSONObject obj) {
        if (!isChannelReady()) return;
        byte[] jsonBytes = obj.toString().getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[1 + jsonBytes.length];
        out[0] = cmd;
        System.arraycopy(jsonBytes, 0, out, 1, jsonBytes.length);
        channelSender.sendFrame(Ipv6DirectTransport.CHANNEL_FILE, out);
    }

    private boolean isChannelReady() {
        return channelSender != null && channelSender.isConnected();
    }

    private void closeIncomingStream(String id, boolean deletePartial) {
        OutputStream os = incomingStreams.remove(id);
        File f = incomingFiles.remove(id);
        if (os != null) {
            try { os.close(); } catch (Exception ignored) {}
        }
        if (deletePartial && f != null && f.exists()) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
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
        List<ActiveTransfer> list = new ArrayList<>(activeTransfers.values());
        Collections.reverse(list);
        return list;
    }
}
