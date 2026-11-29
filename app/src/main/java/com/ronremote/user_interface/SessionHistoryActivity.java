package com.ronremote.user_interface;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.ronremote.R;
import com.ronremote.RonRemoteApplication;
import com.ronremote.device_management.SessionHistoryEntity;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Screen 13: Room SQLite Session History Audit Log.
 */
public class SessionHistoryActivity extends AppCompatActivity {

    private HistoryAdapter adapter;
    private TextView txtEmpty;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_session_history);

        txtEmpty = findViewById(R.id.txt_history_empty);
        RecyclerView recycler = findViewById(R.id.recycler_session_history);
        recycler.setLayoutManager(new LinearLayoutManager(this));
        adapter = new HistoryAdapter();
        recycler.setAdapter(adapter);

        findViewById(R.id.btn_clear_history).setOnClickListener(v ->
                RonRemoteApplication.getInstance().getIoExecutor().execute(() -> {
                    RonRemoteApplication.getInstance().getDatabase().sessionHistoryDao().clearAll();
                    loadHistory();
                }));

        loadHistory();
    }

    private void loadHistory() {
        RonRemoteApplication.getInstance().getIoExecutor().execute(() -> {
            List<SessionHistoryEntity> rows =
                    RonRemoteApplication.getInstance().getDatabase().sessionHistoryDao().getRecentSessions();
            runOnUiThread(() -> {
                adapter.submitList(rows);
                txtEmpty.setVisibility(rows.isEmpty() ? View.VISIBLE : View.GONE);
            });
        });
    }

    static class HistoryAdapter extends RecyclerView.Adapter<HistoryAdapter.VH> {
        private final List<SessionHistoryEntity> items = new ArrayList<>();
        private final DateFormat fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT);

        void submitList(List<SessionHistoryEntity> data) {
            items.clear();
            items.addAll(data);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_session_row, parent, false);
            return new VH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int pos) {
            SessionHistoryEntity s = items.get(pos);
            h.txtPeer.setText(s.peerDeviceName);
            h.txtRole.setText(s.role);
            long durSec = Math.max(0, (s.endedAt - s.startedAt) / 1000L);
            h.txtMetrics.setText(String.format(Locale.US,
                    "%s · %ds · %d ms · %d fps · %.2f MB",
                    fmt.format(new Date(s.startedAt)),
                    durSec,
                    s.avgLatencyMs,
                    s.avgFps,
                    s.bytesTransferred / (1024f * 1024f)));
            h.txtReason.setText("Transport: " + (s.transportMode != null ? s.transportMode : "Firebase WebRTC")
                    + " · Ended: " + s.terminationReason);
        }

        @Override public int getItemCount() { return items.size(); }

        static class VH extends RecyclerView.ViewHolder {
            TextView txtPeer, txtRole, txtMetrics, txtReason;
            VH(View v) {
                super(v);
                txtPeer = v.findViewById(R.id.txt_hist_peer);
                txtRole = v.findViewById(R.id.txt_hist_role);
                txtMetrics = v.findViewById(R.id.txt_hist_metrics);
                txtReason = v.findViewById(R.id.txt_hist_reason);
            }
        }
    }
}
