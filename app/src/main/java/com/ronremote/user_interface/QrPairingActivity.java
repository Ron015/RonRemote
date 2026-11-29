package com.ronremote.user_interface;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.Image;
import android.media.ImageReader;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeWriter;
import com.ronremote.R;
import com.ronremote.RonRemoteApplication;
import com.ronremote.device_management.DeviceEntity;
import com.ronremote.device_management.DeviceRepository;
import com.ronremote.ipv6_network.Ipv6DirectTransport;

import org.json.JSONObject;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Screen 14: Pure-Java QR Code Generator & Camera2/ZXing Scanner for rapid peer-to-peer
 * Firebase-signaled discovery and instant session connection.
 */
public class QrPairingActivity extends AppCompatActivity {

    public static final String EXTRA_START_IN_SCAN_MODE = "extra_start_in_scan_mode";
    private static final int REQ_CAMERA = 7101;
    private static final int REQ_PICK_QR_IMAGE = 7102;

    private View panelMyQr;
    private View panelScanQr;
    private Button btnTabMyQr;
    private Button btnTabScanQr;
    private ImageView imgMyQr;
    private TextView txtDeviceName;
    private TextView txtDeviceId;
    private TextView txtScannerStatus;
    private TextureView textureView;

    private MultiFormatReader qrReader;
    private HandlerThread cameraThread;
    private Handler cameraHandler;
    private CameraDevice cameraDevice;
    private CameraCaptureSession captureSession;
    private ImageReader imageReader;

    private final AtomicBoolean scanHandled = new AtomicBoolean(false);
    private final AtomicBoolean decodingFrame = new AtomicBoolean(false);
    private boolean inScanMode = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_qr_pairing);

        panelMyQr = findViewById(R.id.panel_my_qr);
        panelScanQr = findViewById(R.id.panel_scan_qr);
        btnTabMyQr = findViewById(R.id.btn_tab_my_qr);
        btnTabScanQr = findViewById(R.id.btn_tab_scan_qr);
        imgMyQr = findViewById(R.id.img_my_qr_code);
        txtDeviceName = findViewById(R.id.txt_qr_device_name);
        txtDeviceId = findViewById(R.id.txt_qr_device_id);
        txtScannerStatus = findViewById(R.id.txt_scanner_status);
        textureView = findViewById(R.id.camera_preview_texture);

        qrReader = new MultiFormatReader();
        Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(BarcodeFormat.QR_CODE));
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        qrReader.setHints(hints);

        btnTabMyQr.setOnClickListener(v -> switchMode(false));
        btnTabScanQr.setOnClickListener(v -> switchMode(true));
        findViewById(R.id.btn_refresh_qr).setOnClickListener(v -> generateMyQrCode());
        findViewById(R.id.btn_scan_from_gallery).setOnClickListener(v -> {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            pick.setType("image/*");
            startActivityForResult(pick, REQ_PICK_QR_IMAGE);
        });

        textureView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(@NonNull SurfaceTexture surface, int width, int height) {
                if (inScanMode) {
                    openCameraIfPermitted();
                }
            }

            @Override public void onSurfaceTextureSizeChanged(@NonNull SurfaceTexture surface, int w, int h) {}
            @Override public boolean onSurfaceTextureDestroyed(@NonNull SurfaceTexture surface) {
                closeCamera();
                return true;
            }
            @Override public void onSurfaceTextureUpdated(@NonNull SurfaceTexture surface) {}
        });

        generateMyQrCode();
        boolean startScan = getIntent().getBooleanExtra(EXTRA_START_IN_SCAN_MODE, false);
        switchMode(startScan);
    }

    private void switchMode(boolean scanMode) {
        this.inScanMode = scanMode;
        panelMyQr.setVisibility(scanMode ? View.GONE : View.VISIBLE);
        panelScanQr.setVisibility(scanMode ? View.VISIBLE : View.GONE);

        if (scanMode) {
            scanHandled.set(false);
            txtScannerStatus.setText("Point camera at the Host device's RonRemote QR code");
            openCameraIfPermitted();
        } else {
            closeCamera();
            generateMyQrCode();
        }
    }

    private void generateMyQrCode() {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) {
            Toast.makeText(this, "Sign in required to generate QR code.", Toast.LENGTH_SHORT).show();
            return;
        }
        DeviceRepository repo = new DeviceRepository();
        String savedName = repo.getSavedLocalDeviceName();
        String deviceId = RonRemoteApplication.getInstance().getKeystoreManager().getOrCreateLocalDeviceId();
        String fingerprint = RonRemoteApplication.getInstance().getKeystoreManager().getPublicKeyFingerprint();

        txtDeviceName.setText(savedName);
        txtDeviceId.setText("ID: " + deviceId);

        // Ensure this device is freshly published online in Firebase so scanning connects immediately
        DeviceEntity local = repo.buildLocalDeviceRecord(savedName, user.getUid(), "", Ipv6DirectTransport.DEFAULT_LISTEN_PORT);
        repo.registerLocalDevice(local, null);

        try {
            JSONObject payload = new JSONObject();
            payload.put("app", "RonRemote");
            payload.put("v", 2);
            payload.put("uid", user.getUid());
            payload.put("deviceId", deviceId);
            payload.put("name", savedName);
            payload.put("fp", fingerprint);
            payload.put("ts", System.currentTimeMillis());

            Bitmap qrBitmap = encodeQrBitmap(payload.toString(), 680);
            imgMyQr.setImageBitmap(qrBitmap);
        } catch (Exception e) {
            Toast.makeText(this, "QR generation failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private Bitmap encodeQrBitmap(String content, int sizePx) throws Exception {
        QRCodeWriter writer = new QRCodeWriter();
        BitMatrix matrix = writer.encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx);
        int width = matrix.getWidth();
        int height = matrix.getHeight();
        int[] pixels = new int[width * height];
        int darkNavy = Color.rgb(10, 15, 31);
        for (int y = 0; y < height; y++) {
            int offset = y * width;
            for (int x = 0; x < width; x++) {
                pixels[offset + x] = matrix.get(x, y) ? darkNavy : Color.WHITE;
            }
        }
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height);
        return bitmap;
    }

    private void openCameraIfPermitted() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
            return;
        }
        if (!textureView.isAvailable()) {
            return;
        }
        startCameraThread();
        openBackCamera();
    }

    @SuppressLint("MissingPermission")
    private void openBackCamera() {
        closeCamera();
        try {
            CameraManager manager = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
            if (manager == null) return;
            String selectedId = null;
            for (String id : manager.getCameraIdList()) {
                CameraCharacteristics chars = manager.getCameraCharacteristics(id);
                Integer facing = chars.get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    selectedId = id;
                    break;
                }
            }
            if (selectedId == null && manager.getCameraIdList().length > 0) {
                selectedId = manager.getCameraIdList()[0];
            }
            if (selectedId == null) {
                txtScannerStatus.setText("No camera found. Use 'Decode QR from Gallery Image'.");
                return;
            }
            manager.openCamera(selectedId, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(@NonNull CameraDevice camera) {
                    cameraDevice = camera;
                    startPreviewAndScanSession();
                }

                @Override
                public void onDisconnected(@NonNull CameraDevice camera) {
                    camera.close();
                    cameraDevice = null;
                }

                @Override
                public void onError(@NonNull CameraDevice camera, int error) {
                    camera.close();
                    cameraDevice = null;
                    runOnUiThread(() -> txtScannerStatus.setText("Camera error (" + error + "). Try again."));
                }
            }, cameraHandler);
        } catch (Exception e) {
            txtScannerStatus.setText("Camera init error: " + e.getMessage());
        }
    }

    private void startPreviewAndScanSession() {
        if (cameraDevice == null || !textureView.isAvailable()) return;
        try {
            SurfaceTexture texture = textureView.getSurfaceTexture();
            if (texture == null) return;
            texture.setDefaultBufferSize(640, 480);
            Surface previewSurface = new Surface(texture);

            imageReader = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 2);
            imageReader.setOnImageAvailableListener(reader -> {
                Image img = reader.acquireLatestImage();
                if (img == null) return;
                if (scanHandled.get() || !decodingFrame.compareAndSet(false, true)) {
                    img.close();
                    return;
                }
                try {
                    Image.Plane yPlane = img.getPlanes()[0];
                    ByteBuffer yBuf = yPlane.getBuffer();
                    int rowStride = yPlane.getRowStride();
                    int w = img.getWidth();
                    int h = img.getHeight();
                    byte[] yBytes = new byte[w * h];
                    if (rowStride == w) {
                        yBuf.get(yBytes);
                    } else {
                        byte[] row = new byte[rowStride];
                        for (int r = 0; r < h; r++) {
                            int remaining = yBuf.remaining();
                            int toRead = Math.min(rowStride, remaining);
                            yBuf.get(row, 0, toRead);
                            System.arraycopy(row, 0, yBytes, r * w, Math.min(w, toRead));
                        }
                    }

                    PlanarYUVLuminanceSource source = new PlanarYUVLuminanceSource(
                            yBytes, w, h, 0, 0, w, h, false);
                    BinaryBitmap bitmap = new BinaryBitmap(new HybridBinarizer(source));
                    Result result = qrReader.decodeWithState(bitmap);
                    if (result != null && result.getText() != null) {
                        handleScannedPayload(result.getText());
                    }
                } catch (Exception ignored) {
                    // No QR found in this frame
                } finally {
                    qrReader.reset();
                    img.close();
                    decodingFrame.set(false);
                }
            }, cameraHandler);

            CaptureRequest.Builder builder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            builder.addTarget(previewSurface);
            builder.addTarget(imageReader.getSurface());
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);

            cameraDevice.createCaptureSession(
                    Arrays.asList(previewSurface, imageReader.getSurface()),
                    new CameraCaptureSession.StateCallback() {
                        @Override
                        public void onConfigured(@NonNull CameraCaptureSession session) {
                            captureSession = session;
                            try {
                                session.setRepeatingRequest(builder.build(), null, cameraHandler);
                            } catch (Exception ignored) {
                            }
                        }

                        @Override
                        public void onConfigureFailed(@NonNull CameraCaptureSession session) {
                            runOnUiThread(() -> txtScannerStatus.setText("Camera preview configuration failed."));
                        }
                    },
                    cameraHandler
            );
        } catch (Exception e) {
            runOnUiThread(() -> txtScannerStatus.setText("Scanner failed: " + e.getMessage()));
        }
    }

    private void handleScannedPayload(String rawText) {
        if (!scanHandled.compareAndSet(false, true)) return;
        runOnUiThread(() -> {
            try {
                JSONObject obj = new JSONObject(rawText);
                if (!"RonRemote".equals(obj.optString("app"))) {
                    throw new IllegalArgumentException("Not a RonRemote QR code.");
                }
                FirebaseUser currentUser = FirebaseAuth.getInstance().getCurrentUser();
                if (currentUser == null) {
                    throw new IllegalStateException("Please sign in first.");
                }
                String qrUid = obj.optString("uid", "");
                if (!currentUser.getUid().equals(qrUid)) {
                    throw new SecurityException("QR belongs to a different RonRemote account. Sign in with the same account on both devices.");
                }
                String peerDeviceId = obj.getString("deviceId");
                String peerName = obj.optString("name", "RonRemote Host");
                String localId = RonRemoteApplication.getInstance().getKeystoreManager().getOrCreateLocalDeviceId();
                if (localId.equals(peerDeviceId)) {
                    throw new IllegalArgumentException("You scanned this same device's QR code.");
                }

                Toast.makeText(this, "Connecting to " + peerName + "...", Toast.LENGTH_SHORT).show();
                closeCamera();
                Intent conn = new Intent(this, ConnectionActivity.class);
                conn.putExtra(ConnectionActivity.EXTRA_DEVICE_ID, peerDeviceId);
                conn.putExtra(ConnectionActivity.EXTRA_DEVICE_NAME, peerName);
                conn.putExtra(ConnectionActivity.EXTRA_DEVICE_IPV6, "");
                conn.putExtra(ConnectionActivity.EXTRA_DEVICE_PORT, Ipv6DirectTransport.DEFAULT_LISTEN_PORT);
                startActivity(conn);
                finish();
            } catch (Exception e) {
                txtScannerStatus.setText("Invalid QR: " + e.getMessage());
                Toast.makeText(this, e.getMessage(), Toast.LENGTH_LONG).show();
                scanHandled.set(false);
            }
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_QR_IMAGE && resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
            decodeQrFromUri(data.getData());
        }
    }

    private void decodeQrFromUri(Uri uri) {
        try (InputStream is = getContentResolver().openInputStream(uri)) {
            Bitmap bmp = BitmapFactory.decodeStream(is);
            if (bmp == null) {
                Toast.makeText(this, "Unable to read selected image.", Toast.LENGTH_SHORT).show();
                return;
            }
            int w = bmp.getWidth();
            int h = bmp.getHeight();
            int[] pixels = new int[w * h];
            bmp.getPixels(pixels, 0, w, 0, 0, w, h);
            RGBLuminanceSource source = new RGBLuminanceSource(w, h, pixels);
            BinaryBitmap binary = new BinaryBitmap(new HybridBinarizer(source));
            Result res = qrReader.decodeWithState(binary);
            qrReader.reset();
            if (res != null && res.getText() != null) {
                handleScannedPayload(res.getText());
            } else {
                Toast.makeText(this, "No QR code found in image.", Toast.LENGTH_SHORT).show();
            }
        } catch (Exception e) {
            Toast.makeText(this, "Could not decode QR from image.", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_CAMERA && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            openCameraIfPermitted();
        } else if (requestCode == REQ_CAMERA) {
            txtScannerStatus.setText("Camera permission denied. Grant permission or decode QR from gallery.");
        }
    }

    private void startCameraThread() {
        if (cameraThread == null) {
            cameraThread = new HandlerThread("RonRemoteQrCamera");
            cameraThread.start();
            cameraHandler = new Handler(cameraThread.getLooper());
        }
    }

    private void closeCamera() {
        try {
            if (captureSession != null) {
                captureSession.close();
                captureSession = null;
            }
        } catch (Exception ignored) {}
        try {
            if (cameraDevice != null) {
                cameraDevice.close();
                cameraDevice = null;
            }
        } catch (Exception ignored) {}
        try {
            if (imageReader != null) {
                imageReader.close();
                imageReader = null;
            }
        } catch (Exception ignored) {}
    }

    @Override
    protected void onPause() {
        closeCamera();
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (inScanMode && textureView.isAvailable()) {
            openCameraIfPermitted();
        }
    }

    @Override
    protected void onDestroy() {
        closeCamera();
        if (cameraThread != null) {
            cameraThread.quitSafely();
            cameraThread = null;
            cameraHandler = null;
        }
        super.onDestroy();
    }
}
