package com.ronremote.user_interface;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.ronremote.R;
import com.ronremote.file_transfer.FileTransferManager;
import com.ronremote.security.CompatUtils;
import com.ronremote.session_management.SessionManager;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Screen 9: Full-Storage Real File Manager supporting browsing & managing both Remote
 * (connected Host) and Local Android filesystems, with live transfers, pause/resume/cancel,
 * folder creation, rename, delete, and instant Download/Upload over Firebase-signaled WebRTC.
 */
public class FileManagerActivity extends AppCompatActivity implements FileTransferManager.FileTransferListener {

    private static final int REQ_STORAGE_LEGACY = 6100;
    private static final int REQ_PICK_FILES = 6102;

    private FileTransferManager fileManager;
    private View bannerStoragePerm;
    private View containerTransfers;
    private TextView txtCurrentPath;
    private TextView txtEmpty;
    private EditText inputSearch;
    private Button btnTabRemote;
    private Button btnTabLocal;

    private FileAdapter fileAdapter;
    private TransferAdapter transferAdapter;

    private boolean viewingRemote = true;
    private String localCurrentPath;
    private String remoteCurrentPath = "";
    private String remoteParentPath = "";
    private List<FileTransferManager.RemoteFileEntry> currentUnfilteredEntries = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_file_manager);

        fileManager = SessionManager.getInstance().getFileTransferManager();
        fileManager.setListener(this);
        localCurrentPath = fileManager.getDefaultStorageRoot().getAbsolutePath();

        bannerStoragePerm = findViewById(R.id.banner_storage_permission);
        containerTransfers = findViewById(R.id.container_transfers);
        txtCurrentPath = findViewById(R.id.txt_current_path);
        txtEmpty = findViewById(R.id.txt_fm_empty);
        inputSearch = findViewById(R.id.input_fm_search);
        btnTabRemote = findViewById(R.id.btn_tab_remote_files);
        btnTabLocal = findViewById(R.id.btn_tab_local_files);

        RecyclerView recyclerTransfers = findViewById(R.id.recycler_transfers);
        recyclerTransfers.setLayoutManager(new LinearLayoutManager(this));
        transferAdapter = new TransferAdapter(fileManager);
        recyclerTransfers.setAdapter(transferAdapter);

        RecyclerView recyclerFiles = findViewById(R.id.recycler_files);
        recyclerFiles.setLayoutManager(new LinearLayoutManager(this));
        fileAdapter = new FileAdapter(new FileAdapter.FileClickListener() {
            @Override
            public void onEntryClicked(FileTransferManager.RemoteFileEntry entry) {
                handleEntryTap(entry);
            }

            @Override
            public void onEntryQuickAction(FileTransferManager.RemoteFileEntry entry) {
                handleQuickAction(entry);
            }

            @Override
            public void onEntryLongClicked(FileTransferManager.RemoteFileEntry entry) {
                showFileOptionsDialog(entry);
            }
        });
        recyclerFiles.setAdapter(fileAdapter);

        findViewById(R.id.btn_grant_all_files).setOnClickListener(v ->
                CompatUtils.requestFullStoragePermission(this, REQ_STORAGE_LEGACY));

        findViewById(R.id.btn_fm_upload_picker).setOnClickListener(v -> {
            if (!SessionManager.getInstance().isConnected()) {
                Toast.makeText(this, "Connect to a peer device first to upload files.", Toast.LENGTH_SHORT).show();
                return;
            }
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            startActivityForResult(intent, REQ_PICK_FILES);
        });

        btnTabRemote.setOnClickListener(v -> switchMode(true));
        btnTabLocal.setOnClickListener(v -> switchMode(false));

        findViewById(R.id.btn_fm_up).setOnClickListener(v -> navigateUp());
        findViewById(R.id.btn_fm_home).setOnClickListener(v -> navigateToShortcut(""));
        findViewById(R.id.btn_fm_downloads).setOnClickListener(v -> navigateToShortcut("Download"));
        findViewById(R.id.btn_fm_dcim).setOnClickListener(v -> navigateToShortcut("DCIM"));
        findViewById(R.id.btn_fm_mkdir).setOnClickListener(v -> promptCreateFolder());
        findViewById(R.id.btn_fm_refresh).setOnClickListener(v -> loadCurrentDirectory());

        inputSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                applyFilterAndRender();
            }
            @Override public void afterTextChanged(Editable s) {}
        });

        // Default to Remote Phone when connected, otherwise Local Phone
        switchMode(SessionManager.getInstance().isConnected());
        refreshTransfers();
    }

    @Override
    protected void onResume() {
        super.onResume();
        updatePermissionBanner();
        if (!viewingRemote) {
            loadCurrentDirectory();
        }
    }

    private void updatePermissionBanner() {
        boolean hasPerm = CompatUtils.hasFullStoragePermission(this);
        bannerStoragePerm.setVisibility(hasPerm ? View.GONE : View.VISIBLE);
    }

    private void switchMode(boolean remote) {
        this.viewingRemote = remote;
        fileAdapter.setViewingRemote(remote);
        btnTabRemote.setAlpha(remote ? 1.0f : 0.6f);
        btnTabLocal.setAlpha(remote ? 0.6f : 1.0f);
        loadCurrentDirectory();
    }

    private void loadCurrentDirectory() {
        if (viewingRemote) {
            if (!SessionManager.getInstance().isConnected()) {
                txtCurrentPath.setText("REMOTE: Not connected");
                currentUnfilteredEntries = new ArrayList<>();
                applyFilterAndRender();
                txtEmpty.setText("Connect to a device first, or switch to 'Local Phone' to browse this device.");
                txtEmpty.setVisibility(View.VISIBLE);
                return;
            }
            txtCurrentPath.setText("REMOTE: Loading " + (remoteCurrentPath.isEmpty() ? "/storage/emulated/0" : remoteCurrentPath) + "...");
            fileManager.requestRemoteDirectoryListing(remoteCurrentPath);
        } else {
            txtCurrentPath.setText("LOCAL: " + localCurrentPath);
            currentUnfilteredEntries = fileManager.listLocalDirectory(localCurrentPath);
            applyFilterAndRender();
        }
    }

    private void navigateUp() {
        if (viewingRemote) {
            if (remoteParentPath != null && !remoteParentPath.isEmpty()) {
                remoteCurrentPath = remoteParentPath;
                loadCurrentDirectory();
            }
        } else {
            File cur = new File(localCurrentPath);
            File parent = cur.getParentFile();
            if (parent != null && parent.canRead()) {
                localCurrentPath = parent.getAbsolutePath();
                loadCurrentDirectory();
            }
        }
    }

    private void navigateToShortcut(String relativeFolder) {
        String root = fileManager.getDefaultStorageRoot().getAbsolutePath();
        String target = relativeFolder.isEmpty() ? root : root + "/" + relativeFolder;
        if (viewingRemote) {
            remoteCurrentPath = relativeFolder.isEmpty() ? "" : target;
            loadCurrentDirectory();
        } else {
            File f = new File(target);
            localCurrentPath = f.exists() ? f.getAbsolutePath() : root;
            loadCurrentDirectory();
        }
    }

    private void handleEntryTap(FileTransferManager.RemoteFileEntry entry) {
        if (entry.directory) {
            if (viewingRemote) {
                remoteCurrentPath = entry.fullPath;
            } else {
                localCurrentPath = entry.fullPath;
            }
            inputSearch.setText("");
            loadCurrentDirectory();
        } else {
            showFileOptionsDialog(entry);
        }
    }

    private void handleQuickAction(FileTransferManager.RemoteFileEntry entry) {
        if (entry.directory) {
            handleEntryTap(entry);
            return;
        }
        if (viewingRemote) {
            fileManager.requestRemoteDownload(entry.fullPath);
            Toast.makeText(this, "Downloading " + entry.name + " to Downloads/RonRemote...", Toast.LENGTH_SHORT).show();
        } else {
            if (!SessionManager.getInstance().isConnected()) {
                Toast.makeText(this, "Connect to a remote device first to upload.", Toast.LENGTH_SHORT).show();
                return;
            }
            fileManager.enqueueLocalFileUpload(new File(entry.fullPath), remoteCurrentPath);
            refreshTransfers();
            Toast.makeText(this, "Uploading " + entry.name + " to remote device...", Toast.LENGTH_SHORT).show();
        }
    }

    private void showFileOptionsDialog(FileTransferManager.RemoteFileEntry entry) {
        List<String> actions = new ArrayList<>();
        if (!entry.directory) {
            actions.add(viewingRemote ? "Download to This Phone" : "Upload to Remote Phone");
        } else {
            actions.add("Open Folder");
        }
        actions.add("Rename");
        actions.add("Delete");
        actions.add("Details");

        new AlertDialog.Builder(this)
                .setTitle(entry.name)
                .setItems(actions.toArray(new String[0]), (dialog, which) -> {
                    String choice = actions.get(which);
                    if ("Open Folder".equals(choice)) {
                        handleEntryTap(entry);
                    } else if (choice.startsWith("Download") || choice.startsWith("Upload")) {
                        handleQuickAction(entry);
                    } else if ("Rename".equals(choice)) {
                        promptRename(entry);
                    } else if ("Delete".equals(choice)) {
                        confirmDelete(entry);
                    } else if ("Details".equals(choice)) {
                        showDetailsDialog(entry);
                    }
                })
                .show();
    }

    private void promptCreateFolder() {
        final EditText input = new EditText(this);
        input.setHint("New folder name");
        new AlertDialog.Builder(this)
                .setTitle(viewingRemote ? "Create Folder on Remote Phone" : "Create Local Folder")
                .setView(input)
                .setPositiveButton("Create", (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) return;
                    if (viewingRemote) {
                        fileManager.requestRemoteMkdir(remoteCurrentPath, name);
                    } else {
                        boolean ok = fileManager.createLocalFolder(localCurrentPath, name);
                        Toast.makeText(this, ok ? "Folder created" : "Failed to create folder", Toast.LENGTH_SHORT).show();
                        loadCurrentDirectory();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void promptRename(FileTransferManager.RemoteFileEntry entry) {
        final EditText input = new EditText(this);
        input.setText(entry.name);
        new AlertDialog.Builder(this)
                .setTitle("Rename")
                .setView(input)
                .setPositiveButton("Save", (d, w) -> {
                    String newName = input.getText().toString().trim();
                    if (newName.isEmpty() || newName.equals(entry.name)) return;
                    if (viewingRemote) {
                        fileManager.requestRemoteRename(entry.fullPath, newName);
                    } else {
                        boolean ok = fileManager.renameLocalPath(entry.fullPath, newName);
                        Toast.makeText(this, ok ? "Renamed" : "Rename failed", Toast.LENGTH_SHORT).show();
                        loadCurrentDirectory();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void confirmDelete(FileTransferManager.RemoteFileEntry entry) {
        new AlertDialog.Builder(this)
                .setTitle("Delete " + entry.name + "?")
                .setMessage("This will permanently remove '" + entry.fullPath + "'.")
                .setPositiveButton("Delete", (d, w) -> {
                    if (viewingRemote) {
                        fileManager.requestRemoteDelete(entry.fullPath);
                    } else {
                        boolean ok = fileManager.deleteLocalPath(entry.fullPath);
                        Toast.makeText(this, ok ? "Deleted" : "Delete failed", Toast.LENGTH_SHORT).show();
                        loadCurrentDirectory();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showDetailsDialog(FileTransferManager.RemoteFileEntry entry) {
        String modified = new SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.US).format(new Date(entry.lastModified));
        String info = "Path: " + entry.fullPath
                + "\nType: " + (entry.directory ? "Folder (" + entry.childCount + " items)" : "File")
                + "\nSize: " + formatBytes(entry.sizeBytes)
                + "\nModified: " + modified;
        new AlertDialog.Builder(this)
                .setTitle(entry.name)
                .setMessage(info)
                .setPositiveButton("OK", null)
                .show();
    }

    private void applyFilterAndRender() {
        String query = inputSearch.getText().toString().trim().toLowerCase(Locale.US);
        List<FileTransferManager.RemoteFileEntry> filtered = new ArrayList<>();
        for (FileTransferManager.RemoteFileEntry e : currentUnfilteredEntries) {
            if (query.isEmpty() || e.name.toLowerCase(Locale.US).contains(query)) {
                filtered.add(e);
            }
        }
        fileAdapter.submitList(filtered);
        if (filtered.isEmpty()) {
            txtEmpty.setText(query.isEmpty()
                    ? "Folder is empty (or All Files Access permission is needed)."
                    : "No files matching '" + query + "'");
            txtEmpty.setVisibility(View.VISIBLE);
        } else {
            txtEmpty.setVisibility(View.GONE);
        }
    }

    private void refreshTransfers() {
        List<FileTransferManager.ActiveTransfer> transfers = fileManager.getActiveTransfers();
        transferAdapter.submitList(transfers);
        containerTransfers.setVisibility(transfers.isEmpty() ? View.GONE : View.VISIBLE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_FILES && resultCode == Activity.RESULT_OK && data != null) {
            ClipData clip = data.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    fileManager.enqueueUpload(clip.getItemAt(i).getUri(), remoteCurrentPath);
                }
            } else if (data.getData() != null) {
                fileManager.enqueueUpload(data.getData(), remoteCurrentPath);
            }
            refreshTransfers();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_STORAGE_LEGACY) {
            updatePermissionBanner();
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                loadCurrentDirectory();
            }
        }
    }

    @Override
    public void onRemoteDirectoryListed(
            String currentPath,
            String parentPath,
            boolean remoteHasPermission,
            List<FileTransferManager.RemoteFileEntry> entries
    ) {
        runOnUiThread(() -> {
            remoteCurrentPath = currentPath;
            remoteParentPath = parentPath;
            if (!viewingRemote) return;
            txtCurrentPath.setText("REMOTE: " + currentPath + " (" + entries.size() + " items)");
            currentUnfilteredEntries = entries;
            applyFilterAndRender();
            if (!remoteHasPermission) {
                Toast.makeText(this, "Grant 'All Files Access' on the remote Host phone to see all folders.", Toast.LENGTH_LONG).show();
            }
        });
    }

    @Override
    public void onTransferUpdated(FileTransferManager.ActiveTransfer transfer) {
        runOnUiThread(this::refreshTransfers);
    }

    @Override
    public void onRemoteOperationMessage(String message, boolean refreshNeeded) {
        runOnUiThread(() -> {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
            if (refreshNeeded) {
                loadCurrentDirectory();
            }
        });
    }

    @Override
    public void onError(String message) {
        runOnUiThread(() -> Toast.makeText(this, message, Toast.LENGTH_LONG).show());
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024f);
        if (bytes < 1024L * 1024L * 1024L) return String.format(Locale.US, "%.2f MB", bytes / (1024f * 1024f));
        return String.format(Locale.US, "%.2f GB", bytes / (1024f * 1024f * 1024f));
    }

    private static String badgeForEntry(FileTransferManager.RemoteFileEntry e) {
        if (e.directory) return "DIR";
        String n = e.name.toLowerCase(Locale.US);
        if (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp") || n.endsWith(".gif")) return "IMG";
        if (n.endsWith(".mp4") || n.endsWith(".mkv") || n.endsWith(".mov") || n.endsWith(".webm")) return "VID";
        if (n.endsWith(".mp3") || n.endsWith(".wav") || n.endsWith(".m4a") || n.endsWith(".ogg")) return "AUD";
        if (n.endsWith(".pdf")) return "PDF";
        if (n.endsWith(".apk")) return "APK";
        if (n.endsWith(".zip") || n.endsWith(".rar") || n.endsWith(".7z") || n.endsWith(".tar")) return "ZIP";
        if (n.endsWith(".txt") || n.endsWith(".log") || n.endsWith(".json") || n.endsWith(".xml")) return "TXT";
        return "FILE";
    }

    static class FileAdapter extends RecyclerView.Adapter<FileAdapter.VH> {
        interface FileClickListener {
            void onEntryClicked(FileTransferManager.RemoteFileEntry entry);
            void onEntryQuickAction(FileTransferManager.RemoteFileEntry entry);
            void onEntryLongClicked(FileTransferManager.RemoteFileEntry entry);
        }

        private final List<FileTransferManager.RemoteFileEntry> items = new ArrayList<>();
        private final FileClickListener listener;
        private final SimpleDateFormat dateFmt = new SimpleDateFormat("dd MMM HH:mm", Locale.US);
        private boolean viewingRemote = true;

        FileAdapter(FileClickListener listener) {
            this.listener = listener;
        }

        void setViewingRemote(boolean remote) {
            this.viewingRemote = remote;
            notifyDataSetChanged();
        }

        void submitList(List<FileTransferManager.RemoteFileEntry> data) {
            items.clear();
            items.addAll(data);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_file_row, parent, false);
            return new VH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int pos) {
            FileTransferManager.RemoteFileEntry e = items.get(pos);
            h.txtBadge.setText(badgeForEntry(e));
            h.txtName.setText(e.name);
            String dateStr = e.lastModified > 0 ? dateFmt.format(new Date(e.lastModified)) : "";
            if (e.directory) {
                h.txtMeta.setText(e.childCount + " items" + (dateStr.isEmpty() ? "" : " · " + dateStr));
                h.btnQuickAction.setText("Open");
            } else {
                h.txtMeta.setText(formatBytes(e.sizeBytes) + (dateStr.isEmpty() ? "" : " · " + dateStr));
                h.btnQuickAction.setText(viewingRemote ? "Get" : "Send");
            }
            h.itemView.setOnClickListener(v -> listener.onEntryClicked(e));
            h.itemView.setOnLongClickListener(v -> {
                listener.onEntryLongClicked(e);
                return true;
            });
            h.btnQuickAction.setOnClickListener(v -> listener.onEntryQuickAction(e));
        }

        @Override public int getItemCount() { return items.size(); }

        static class VH extends RecyclerView.ViewHolder {
            TextView txtBadge, txtName, txtMeta;
            Button btnQuickAction;

            VH(View v) {
                super(v);
                txtBadge = v.findViewById(R.id.txt_file_badge);
                txtName = v.findViewById(R.id.txt_file_name);
                txtMeta = v.findViewById(R.id.txt_file_meta);
                btnQuickAction = v.findViewById(R.id.btn_file_quick_action);
            }
        }
    }

    static class TransferAdapter extends RecyclerView.Adapter<TransferAdapter.VH> {
        private final List<FileTransferManager.ActiveTransfer> items = new ArrayList<>();
        private final FileTransferManager manager;

        TransferAdapter(FileTransferManager manager) {
            this.manager = manager;
        }

        void submitList(List<FileTransferManager.ActiveTransfer> data) {
            items.clear();
            items.addAll(data);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_transfer_row, parent, false);
            return new VH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int pos) {
            FileTransferManager.ActiveTransfer t = items.get(pos);
            h.txtName.setText(t.direction + " · " + t.fileName);
            h.txtState.setText(t.state + " " + t.getProgressPercent() + "%");
            h.progress.setProgress(t.getProgressPercent());
            h.txtSpeed.setText(formatBytes(t.transferredBytes) + " / " + formatBytes(t.totalBytes)
                    + " · " + formatBytes(t.speedBytesPerSec) + "/s");

            boolean isPaused = "PAUSED".equals(t.state);
            boolean active = "RUNNING".equals(t.state) || isPaused;
            h.btnPauseResume.setEnabled(active);
            h.btnCancel.setEnabled(active);
            h.btnPauseResume.setText(isPaused ? "Resume" : "Pause");
            h.btnPauseResume.setOnClickListener(v -> {
                if (isPaused) manager.resumeTransfer(t.transferId);
                else manager.pauseTransfer(t.transferId);
            });
            h.btnCancel.setOnClickListener(v -> manager.cancelTransfer(t.transferId));
        }

        @Override public int getItemCount() { return items.size(); }

        static class VH extends RecyclerView.ViewHolder {
            TextView txtName, txtState, txtSpeed;
            ProgressBar progress;
            Button btnPauseResume, btnCancel;

            VH(View v) {
                super(v);
                txtName = v.findViewById(R.id.txt_transfer_name);
                txtState = v.findViewById(R.id.txt_transfer_state);
                txtSpeed = v.findViewById(R.id.txt_transfer_speed);
                progress = v.findViewById(R.id.progress_transfer);
                btnPauseResume = v.findViewById(R.id.btn_transfer_pause_resume);
                btnCancel = v.findViewById(R.id.btn_transfer_cancel);
            }
        }
    }
}
