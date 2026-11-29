package com.ronremote.user_interface;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.ronremote.R;
import com.ronremote.file_transfer.FileTransferManager;
import com.ronremote.session_management.SessionManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Screen 9: Storage Access Framework (SAF) File Manager with multi-file upload queue,
 * live speed/progress display, pause/resume, and cancel controls.
 */
public class FileManagerActivity extends AppCompatActivity implements FileTransferManager.FileTransferListener {

    private static final int REQ_SAF_TREE = 6101;
    private static final int REQ_PICK_FILES = 6102;

    private FileTransferManager fileManager;
    private TextView txtSafPath;
    private FileAdapter fileAdapter;
    private TransferAdapter transferAdapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_file_manager);

        fileManager = SessionManager.getInstance().getFileTransferManager();
        fileManager.setListener(this);

        txtSafPath = findViewById(R.id.txt_saf_path);
        RecyclerView recyclerTransfers = findViewById(R.id.recycler_transfers);
        RecyclerView recyclerFiles = findViewById(R.id.recycler_files);

        recyclerTransfers.setLayoutManager(new LinearLayoutManager(this));
        transferAdapter = new TransferAdapter(fileManager);
        recyclerTransfers.setAdapter(transferAdapter);

        recyclerFiles.setLayoutManager(new LinearLayoutManager(this));
        fileAdapter = new FileAdapter();
        recyclerFiles.setAdapter(fileAdapter);

        findViewById(R.id.btn_pick_saf_folder).setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(intent, REQ_SAF_TREE);
        });

        findViewById(R.id.btn_upload_file).setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            startActivityForResult(intent, REQ_PICK_FILES);
        });

        refreshLists();
    }

    private void refreshLists() {
        transferAdapter.submitList(fileManager.getActiveTransfers());
        fileAdapter.submitList(fileManager.listLocalApprovedFolder());
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != Activity.RESULT_OK || data == null) return;

        if (requestCode == REQ_SAF_TREE && data.getData() != null) {
            Uri treeUri = data.getData();
            fileManager.setApprovedRootFolder(treeUri, true);
            txtSafPath.setText("SAF Root: " + treeUri.getPath());
            fileAdapter.submitList(fileManager.listLocalApprovedFolder());
        } else if (requestCode == REQ_PICK_FILES) {
            ClipData clip = data.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    fileManager.enqueueUpload(clip.getItemAt(i).getUri());
                }
            } else if (data.getData() != null) {
                fileManager.enqueueUpload(data.getData());
            }
            transferAdapter.submitList(fileManager.getActiveTransfers());
        }
    }

    @Override
    public void onRemoteDirectoryListed(List<FileTransferManager.RemoteFileEntry> entries) {
        runOnUiThread(() -> fileAdapter.submitList(entries));
    }

    @Override
    public void onTransferUpdated(FileTransferManager.ActiveTransfer transfer) {
        runOnUiThread(() -> transferAdapter.submitList(fileManager.getActiveTransfers()));
    }

    @Override
    public void onError(String message) {
        runOnUiThread(() -> Toast.makeText(this, message, Toast.LENGTH_LONG).show());
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024f);
        return String.format(Locale.US, "%.2f MB", bytes / (1024f * 1024f));
    }

    static class FileAdapter extends RecyclerView.Adapter<FileAdapter.VH> {
        private final List<FileTransferManager.RemoteFileEntry> items = new ArrayList<>();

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
            h.txtName.setText(e.directory ? "[DIR] " + e.name : e.name);
            h.txtMeta.setText(e.directory ? "Directory" : formatBytes(e.sizeBytes));
        }

        @Override public int getItemCount() { return items.size(); }

        static class VH extends RecyclerView.ViewHolder {
            TextView txtName, txtMeta;
            VH(View v) {
                super(v);
                txtName = v.findViewById(R.id.txt_file_name);
                txtMeta = v.findViewById(R.id.txt_file_meta);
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
