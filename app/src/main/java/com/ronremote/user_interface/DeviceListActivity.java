package com.ronremote.user_interface;

import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.ronremote.R;
import com.ronremote.RonRemoteApplication;
import com.ronremote.device_discovery.DeviceDiscoveryManager;

import java.util.ArrayList;
import java.util.List;

/**
 * Screen 4: Live Firebase-discovered authorized Android peer list with IPv6 reachability badges.
 */
public class DeviceListActivity extends AppCompatActivity {

    private DeviceDiscoveryManager discoveryManager;
    private DeviceAdapter adapter;
    private TextView txtEmpty;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_device_list);

        txtEmpty = findViewById(R.id.txt_devices_empty);
        RecyclerView recycler = findViewById(R.id.recycler_devices);
        recycler.setLayoutManager(new LinearLayoutManager(this));
        adapter = new DeviceAdapter(device -> {
            Intent intent = new Intent(DeviceListActivity.this, ConnectionActivity.class);
            intent.putExtra(ConnectionActivity.EXTRA_DEVICE_ID, device.entity.deviceId);
            intent.putExtra(ConnectionActivity.EXTRA_DEVICE_NAME, device.entity.deviceName);
            intent.putExtra(ConnectionActivity.EXTRA_DEVICE_IPV6, device.entity.ipv6Address);
            intent.putExtra(ConnectionActivity.EXTRA_DEVICE_PORT, device.entity.ipv6Port);
            startActivity(intent);
        });
        recycler.setAdapter(adapter);

        findViewById(R.id.btn_scan_qr_top).setOnClickListener(v -> {
            Intent qr = new Intent(this, QrPairingActivity.class);
            qr.putExtra(QrPairingActivity.EXTRA_START_IN_SCAN_MODE, true);
            startActivity(qr);
        });

        findViewById(R.id.btn_add_device_top).setOnClickListener(v ->
                startActivity(new Intent(this, AddDeviceActivity.class)));

        discoveryManager = new DeviceDiscoveryManager();
        String localId = RonRemoteApplication.getInstance().getKeystoreManager().getOrCreateLocalDeviceId();
        discoveryManager.startDiscovery(localId, new DeviceDiscoveryManager.DiscoveryCallback() {
            @Override
            public void onDevicesChanged(List<DeviceDiscoveryManager.DiscoveredDevice> devices) {
                runOnUiThread(() -> {
                    adapter.submitList(devices);
                    txtEmpty.setVisibility(devices.isEmpty() ? View.VISIBLE : View.GONE);
                });
            }

            @Override
            public void onDiscoveryError(String message) {
                runOnUiThread(() -> {
                    txtEmpty.setText("Discovery error: " + message);
                    txtEmpty.setVisibility(View.VISIBLE);
                });
            }
        });
    }

    @Override
    protected void onDestroy() {
        discoveryManager.stopDiscovery();
        super.onDestroy();
    }

    static class DeviceAdapter extends RecyclerView.Adapter<DeviceAdapter.VH> {
        interface OnConnectClick {
            void onConnect(DeviceDiscoveryManager.DiscoveredDevice device);
        }

        private final List<DeviceDiscoveryManager.DiscoveredDevice> items = new ArrayList<>();
        private final OnConnectClick listener;

        DeviceAdapter(OnConnectClick listener) {
            this.listener = listener;
        }

        void submitList(List<DeviceDiscoveryManager.DiscoveredDevice> data) {
            items.clear();
            items.addAll(data);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_device_row, parent, false);
            return new VH(view);
        }

        @Override
        public void onBindViewHolder(@NonNull VH holder, int position) {
            DeviceDiscoveryManager.DiscoveredDevice d = items.get(position);
            holder.txtName.setText(d.entity.deviceName);
            holder.txtStatus.setText(d.reachabilityNote);
            holder.txtIpv6.setText("Firebase Signaling · " + d.entity.modelName + " (API " + d.entity.androidApiLevel + ")");
            holder.btnConnect.setEnabled(d.entity.online);
            holder.btnConnect.setOnClickListener(v -> listener.onConnect(d));
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        static class VH extends RecyclerView.ViewHolder {
            TextView txtName, txtStatus, txtIpv6;
            Button btnConnect;

            VH(View itemView) {
                super(itemView);
                txtName = itemView.findViewById(R.id.txt_item_device_name);
                txtStatus = itemView.findViewById(R.id.txt_item_device_status);
                txtIpv6 = itemView.findViewById(R.id.txt_item_device_ipv6);
                btnConnect = itemView.findViewById(R.id.btn_item_connect);
            }
        }
    }
}
